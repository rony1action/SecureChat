package com.securechat.app.data.repository

import android.util.Log
import com.securechat.app.crypto.E2eeCrypto
import com.securechat.app.crypto.KeyManager
import com.securechat.app.data.FirebaseConfig
import com.securechat.app.data.model.*
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.PersistentCacheSettings
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

class ChatRepository {
    private val auth = FirebaseAuth.getInstance()
    private val db = FirebaseFirestore.getInstance(FirebaseConfig.FIRESTORE_DATABASE_ID).apply {
        runCatching {
            firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(
                    PersistentCacheSettings.newBuilder()
                        .setSizeBytes(100L * 1024L * 1024L)
                        .build()
                )
                .build()
        }
    }

    fun getCurrentUser() = auth.currentUser

    fun newMessageId(chatId: String): String =
        db.collection("chats").document(chatId).collection("messages").document().id

    fun getCachedChats(userId: String): List<Chat>? = chatsCache[userId]

    fun getCachedMessages(chatId: String): List<Message>? = messagesCache[chatId]

    fun getCachedUserProfile(userId: String): UserProfile? = profileCache[userId]

    fun getCachedSuggestedUsers(): List<UserProfile>? = suggestedUsersCache

    fun getOwnPublicKeyBase64(): String? {
        val uid = auth.currentUser?.uid ?: return null
        return profileCache[uid]?.publicKey?.takeIf { it.isNotBlank() }
            ?: KeyManager.getCachedPublicKeyBase64(uid)
    }

    fun clearSessionCaches() {
        chatsCache.clear()
        messagesCache.clear()
        profileCache.clear()
        suggestedUsersCache = null
        decryptedTextCache.clear()
        decryptedImageCache.clear()
        KeyManager.clearMemoryKeys()
    }

    fun getChats(): Flow<List<Chat>> = callbackFlow {
        val userId = auth.currentUser?.uid ?: run {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val listener = db.collection("chats")
            .whereArrayContains("participants", userId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e("ChatRepository", "Error fetching chats", error)
                    close(error)
                    return@addSnapshotListener
                }
                launch {
                    val chats = snapshot?.documents?.map { doc ->
                        async { doc.toChat(userId) }
                    }?.awaitAll()?.filterNotNull()
                        ?.sortedByDescending { it.updatedAt.seconds * 1_000_000_000L + it.updatedAt.nanoseconds }
                        ?: emptyList()
                    chatsCache[userId] = chats
                    trySend(chats)
                }
            }
        awaitClose { listener.remove() }
    }

    private suspend fun DocumentSnapshot.toChat(userId: String): Chat? {
        val participants = get("participants") as? List<*> ?: return null
        val participantIds = participants.mapNotNull { it as? String }
        if (participantIds.isEmpty()) return null

        val unreadCountRaw = get("unreadCount") as? Map<*, *> ?: emptyMap<Any, Any>()
        val parsedUnreadCount = unreadCountRaw.entries
            .mapNotNull { (key, value) ->
                val userKey = key as? String ?: return@mapNotNull null
                val count = (value as? Number)?.toLong() ?: 0L
                userKey to count
            }
            .toMap()

        // Web Sidebar parity: unread = messages from others with status !== "seen" (see React reduce on messages).
        val resolvedUnreadForUser = countUnreadMessagesLikeWeb(chatId = id, userId = userId)

        val mapVal = parsedUnreadCount[userId]
        if (mapVal == null || mapVal != resolvedUnreadForUser) {
            db.collection("chats").document(id)
                .update("unreadCount.$userId", resolvedUnreadForUser)
                .addOnFailureListener { e ->
                    Log.w("ChatRepository", "Failed to sync unreadCount for chat $id", e)
                }
        }

        val resolvedUnreadCount = parsedUnreadCount + (userId to resolvedUnreadForUser)
        val lastMessageId = getString("lastMessageId") ?: ""
        val otherUserId = participantIds.find { it != userId } ?: userId
        val parsedLastMessage = parseLastMessage(get("lastMessage") as? Map<*, *>)
        val decryptedLastMessage = parsedLastMessage?.let {
            decryptLastMessage(id, lastMessageId, it, userId, otherUserId)
        }

        return Chat(
            id = id,
            participants = participantIds,
            lastMessage = decryptedLastMessage,
            lastMessageId = lastMessageId,
            unreadCount = resolvedUnreadCount,
            updatedAt = parseFlexibleTimestamp(get("updatedAt")) ?: Timestamp.now(),
            createdAt = parseFlexibleTimestamp(get("createdAt")) ?: Timestamp.now()
        )
    }

    /**
     * Matches web `Sidebar` chatMeta: reduce over message docs where
     * `senderId !== currentUser && message.status !== 'seen'`.
     */
    private suspend fun countUnreadMessagesLikeWeb(chatId: String, userId: String): Long {
        return try {
            val snapshot = db.collection("chats")
                .document(chatId)
                .collection("messages")
                .whereNotEqualTo("status", "seen")
                .get()
                .await()
            snapshot.documents.count { doc ->
                val senderId = doc.getString("senderId")
                senderId != null && senderId != userId
            }.toLong()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("ChatRepository", "Error counting unread messages", e)
            0L
        }
    }

    private fun parseLastMessage(raw: Map<*, *>?): LastMessage? {
        if (raw == null) return null

        val text = raw["text"] as? String ?: ""
        val senderId = raw["senderId"] as? String ?: ""
        val status = raw["status"] as? String ?: "sent"
        val timestamp = parseFlexibleTimestamp(raw["timestamp"]) ?: Timestamp.now()
        val encrypted = raw["encrypted"] as? Boolean ?: E2eeCrypto.isCiphertext(text)
        val senderPublicKey = raw["senderPublicKey"] as? String ?: ""
        val recipientPublicKey = raw["recipientPublicKey"] as? String ?: ""

        if (text.isBlank() && senderId.isBlank()) return null

        return LastMessage(
            text = text,
            senderId = senderId,
            timestamp = timestamp,
            status = status,
            encrypted = encrypted,
            senderPublicKey = senderPublicKey,
            recipientPublicKey = recipientPublicKey
        )
    }

    private suspend fun resolvePeerPublicKey(otherUserId: String): String {
        if (otherUserId.isBlank()) return ""
        profileCache[otherUserId]?.publicKey?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching {
            val doc = db.collection("users").document(otherUserId).get().await()
            val profile = doc.toObject(UserProfile::class.java)?.copy(uid = doc.id)
            if (profile != null) {
                profileCache[otherUserId] = profile
            }
            profile?.publicKey ?: ""
        }.getOrDefault("")
    }

    private suspend fun decryptLastMessage(
        chatId: String,
        lastMessageId: String,
        lastMessage: LastMessage,
        myUid: String,
        otherUserId: String
    ): LastMessage {
        if (!lastMessage.encrypted && !E2eeCrypto.isCiphertext(lastMessage.text)) {
            return lastMessage
        }
        val peerKey = if (lastMessage.senderId == myUid) {
            lastMessage.recipientPublicKey.ifBlank { resolvePeerPublicKey(otherUserId) }
        } else {
            lastMessage.senderPublicKey.ifBlank { resolvePeerPublicKey(otherUserId) }
        }
        val secretKey = KeyManager.getOrDeriveConversationKey(myUid, otherUserId, peerKey)
        val aad = E2eeCrypto.buildAad(chatId, lastMessageId, lastMessage.senderId)
        val decrypted = if (secretKey != null) {
            E2eeCrypto.decrypt(lastMessage.text, secretKey, aad)
        } else {
            null
        }
        return lastMessage.copy(
            text = decrypted ?: "New message",
            encrypted = true
        )
    }

    private suspend fun decryptMessage(
        chatId: String,
        message: Message,
        myUid: String,
        otherUserId: String
    ): Message {
        val textIsCipher = E2eeCrypto.isCiphertext(message.text)
        val imageIsCipher = E2eeCrypto.isCiphertext(message.imageUrl)
        if (!message.encrypted && !textIsCipher && !imageIsCipher) {
            return message
        }

        val effectiveOtherUid = otherUserId.ifBlank { myUid }
        val peerKey = if (message.senderId == myUid) {
            message.recipientPublicKey.ifBlank { resolvePeerPublicKey(effectiveOtherUid) }
        } else {
            message.senderPublicKey.ifBlank { resolvePeerPublicKey(effectiveOtherUid) }
        }

        val secretKey = KeyManager.getOrDeriveConversationKey(myUid, effectiveOtherUid, peerKey)
        val aad = E2eeCrypto.buildAad(chatId, message.id, message.senderId)

        var failed = false
        val plainText = if (textIsCipher) {
            val cacheKey = "$myUid|txt|${message.id}|${message.text.hashCode()}"
            decryptedTextCache[cacheKey] ?: run {
                val dec = secretKey?.let { E2eeCrypto.decrypt(message.text, it, aad) }
                if (dec != null) {
                    decryptedTextCache[cacheKey] = dec
                    dec
                } else {
                    failed = true
                    ""
                }
            }
        } else {
            message.text
        }

        val rawImage = message.imageUrl
        val plainImage = if (rawImage != null && imageIsCipher) {
            val cacheKey = "$myUid|img|${message.id}|${rawImage.hashCode()}"
            decryptedImageCache[cacheKey] ?: run {
                val dec = secretKey?.let { E2eeCrypto.decrypt(rawImage, it, aad) }
                if (dec != null) {
                    decryptedImageCache[cacheKey] = dec
                    dec
                } else {
                    failed = true
                    null
                }
            }
        } else {
            rawImage
        }

        return message.copy(
            text = plainText,
            imageUrl = plainImage,
            encrypted = true,
            isDecryptionFailed = failed
        )
    }

    /** Firestore map values are often [Long] or [Integer]; never use `as? Long` alone. */
    private fun parseFirestoreLong(value: Any?): Long =
        (value as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L

    private fun parseFlexibleTimestamp(value: Any?): Timestamp? {
        return when (value) {
            is Timestamp -> value
            is Date -> Timestamp(value)
            is Number -> Timestamp(Date(value.toLong()))
            is String -> {
                runCatching { Timestamp(Date(Instant.parse(value).toEpochMilli())) }.getOrNull()
            }
            else -> null
        }
    }

    fun getMessages(chatId: String, otherUserIdHint: String = ""): Flow<List<Message>> = callbackFlow {
        var decryptJob: Job? = null
        val listener = db.collection("chats").document(chatId).collection("messages")
            .orderBy("timestamp", Query.Direction.ASCENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e("ChatRepository", "Error fetching messages", error)
                    close(error)
                    return@addSnapshotListener
                }
                val rawMessages = snapshot?.documents?.mapNotNull { doc ->
                    runCatching { doc.toObject(Message::class.java)?.copy(id = doc.id) }.getOrNull()
                } ?: emptyList()

                decryptJob?.cancel()
                decryptJob = launch(Dispatchers.Default) {
                    val myUid = auth.currentUser?.uid.orEmpty()
                    val resolvedOtherUid = otherUserIdHint.ifBlank {
                        chatsCache[myUid]?.find { it.id == chatId }?.participants?.find { it != myUid }
                            ?: rawMessages.firstOrNull { it.senderId != myUid }?.senderId
                            ?: myUid
                    }
                    val decrypted = rawMessages.map { msg ->
                        decryptMessage(chatId, msg, myUid, resolvedOtherUid)
                    }
                    messagesCache[chatId] = decrypted
                    trySend(decrypted)
                }
            }
        awaitClose {
            decryptJob?.cancel()
            listener.remove()
        }
    }

    suspend fun sendMessage(
        chatId: String,
        text: String,
        imageUrl: String? = null,
        messageId: String? = null
    ) {
        runCatching { sendMessageOrThrow(chatId, text, imageUrl, messageId) }
    }

    suspend fun sendMessageOrThrow(
        chatId: String,
        text: String,
        imageUrl: String? = null,
        messageId: String? = null
    ) = withContext(Dispatchers.IO + NonCancellable) {
        val userId = auth.currentUser?.uid ?: throw IllegalStateException("Not authenticated")
        val chatRef = db.collection("chats").document(chatId)

        val chatDoc = chatRef.get().await()
        val participants = (chatDoc.get("participants") as? List<*>)
            ?.mapNotNull { it as? String }
            ?: emptyList()
        val otherUserId = participants.find { it != userId } ?: ""

        val effectiveMsgId = messageId?.takeIf { it.isNotBlank() }
            ?: chatRef.collection("messages").document().id
        val messageRef = chatRef.collection("messages").document(effectiveMsgId)
        val timestamp = Timestamp.now()

        // Ensure local E2EE keypair exists and encrypt when peer has published a public key.
        val identity = KeyManager.getOrCreateIdentityKeyPair(userId)
        val myPubKey = identity?.let { E2eeCrypto.encodePublicKey(it.public) } ?: ""
        val effectiveOtherId = otherUserId.ifBlank { userId }
        val peerPubKey = if (myPubKey.isNotBlank()) resolvePeerPublicKey(effectiveOtherId) else ""
        val sharedKey = if (identity != null && peerPubKey.isNotBlank()) {
            KeyManager.getOrDeriveConversationKey(userId, effectiveOtherId, peerPubKey)
        } else {
            null
        }

        val useE2ee = sharedKey != null && myPubKey.isNotBlank() && peerPubKey.isNotBlank()
        val previewPlain = when {
            imageUrl != null && text.isNotBlank() -> "\uD83D\uDCF7 $text"
            imageUrl != null -> "\uD83D\uDCF7 Image"
            else -> text
        }

        val wireText: String
        val wireImage: String?
        val wireLastText: String
        if (useE2ee && sharedKey != null) {
            val aad = E2eeCrypto.buildAad(chatId, effectiveMsgId, userId)
            wireText = if (text.isNotEmpty()) E2eeCrypto.encrypt(text, sharedKey, aad) else ""
            wireImage = imageUrl?.let { E2eeCrypto.encrypt(it, sharedKey, aad) }
            wireLastText = E2eeCrypto.encrypt(previewPlain, sharedKey, aad)

            // Seed decrypted caches immediately so local snapshot echoes never re-decrypt.
            if (text.isNotEmpty()) {
                decryptedTextCache["$userId|txt|$effectiveMsgId|${wireText.hashCode()}"] = text
            }
            if (imageUrl != null && wireImage != null) {
                decryptedImageCache["$userId|img|$effectiveMsgId|${wireImage.hashCode()}"] = imageUrl
            }
        } else {
            wireText = text
            wireImage = imageUrl
            wireLastText = previewPlain
        }

        val messageData = hashMapOf<String, Any>(
            "id" to effectiveMsgId,
            "text" to wireText,
            "senderId" to userId,
            "timestamp" to timestamp,
            "status" to "sent",
            "encrypted" to useE2ee
        )
        if (wireImage != null) messageData["imageUrl"] = wireImage
        if (useE2ee) {
            messageData["encryptionVersion"] = 1
            messageData["senderPublicKey"] = myPubKey
            messageData["recipientPublicKey"] = peerPubKey
        }

        val lastMessageData = hashMapOf<String, Any>(
            "text" to wireLastText,
            "senderId" to userId,
            "timestamp" to timestamp,
            "status" to "sent",
            "encrypted" to useE2ee
        )
        if (useE2ee) {
            lastMessageData["senderPublicKey"] = myPubKey
            lastMessageData["recipientPublicKey"] = peerPubKey
        }

        val batch = db.batch()
        batch.set(messageRef, messageData)

        val updateData = mutableMapOf<String, Any>(
            "lastMessage" to lastMessageData,
            "lastMessageId" to effectiveMsgId,
            "updatedAt" to timestamp,
            "lastReadAt.$userId" to timestamp,
            "unreadCount.$userId" to 0L
        )

        if (otherUserId.isNotEmpty() && otherUserId != userId) {
            updateData["unreadCount.$otherUserId"] = FieldValue.increment(1)
        }

        batch.update(chatRef, updateData)
        batch.commit().await()
    }

    suspend fun markMessagesAsSeen(chatId: String) = withContext(Dispatchers.IO + NonCancellable) {
        val userId = auth.currentUser?.uid ?: return@withContext
        val chatRef = db.collection("chats").document(chatId)

        try {
            val chatDoc = chatRef.get().await()
            if (!chatDoc.exists()) {
                return@withContext
            }

            val participants = (chatDoc.get("participants") as? List<*>)
                ?.mapNotNull { it as? String }
                ?: emptyList()
            val otherUserId = participants.find { it != userId } ?: return@withContext

            val unreadMap = chatDoc.get("unreadCount") as? Map<*, *>
            val unreadFromMap = parseFirestoreLong(unreadMap?.get(userId))

            val previousLastReadAt = parseFlexibleTimestamp((chatDoc.get("lastReadAt") as? Map<*, *>)?.get(userId))
                ?: parseFlexibleTimestamp(chatDoc.get("createdAt"))
                ?: Timestamp(Date(0L))

            val lastMsg = chatDoc.get("lastMessage") as? Map<*, *>
            val lastMsgTimestamp = parseFlexibleTimestamp(lastMsg?.get("timestamp"))
            val lastMessageFromOtherUnseen = lastMsg != null &&
                lastMsg["senderId"] == otherUserId &&
                lastMsgTimestamp != null &&
                lastMsgTimestamp > previousLastReadAt &&
                (lastMsg["status"] as? String ?: "sent") != "seen"

            // Single-field inequality avoids composite index while matching unseen messages.
            val unseenFromOther = chatRef.collection("messages")
                .whereNotEqualTo("status", "seen")
                .get().await()
                .documents
                .filter { doc -> doc.getString("senderId") == otherUserId }

            val shouldFullMark =
                unreadFromMap > 0L || lastMessageFromOtherUnseen || unseenFromOther.isNotEmpty()
            if (!shouldFullMark) {
                return@withContext
            }
            val seenAt = Timestamp.now()

            val headerBatch = db.batch()
            val headerUpdates = mutableMapOf<String, Any>(
                "lastReadAt.$userId" to seenAt,
                "unreadCount.$userId" to 0L
            )
            if (lastMessageFromOtherUnseen) {
                headerUpdates["lastMessage.status"] = "seen"
            }
            headerBatch.update(chatRef, headerUpdates)

            val chunks = unseenFromOther.chunked(450)
            if (chunks.isEmpty()) {
                headerBatch.commit().await()
            } else {
                chunks.first().forEach { doc ->
                    headerBatch.update(doc.reference, "status", "seen")
                }
                headerBatch.commit().await()
                chunks.drop(1).forEach { chunk ->
                    val batch = db.batch()
                    chunk.forEach { doc ->
                        batch.update(doc.reference, "status", "seen")
                    }
                    batch.commit().await()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("ChatRepository", "Error marking messages as seen", e)
        }
    }

    suspend fun searchUsers(searchQuery: String): List<UserProfile> {
        return runCatching { searchUsersOrThrow(searchQuery) }.getOrDefault(emptyList())
    }

    suspend fun searchUsersOrThrow(searchQuery: String): List<UserProfile> = coroutineScope {
        if (searchQuery.isBlank()) return@coroutineScope emptyList()
        val userId = auth.currentUser?.uid ?: return@coroutineScope emptyList()
        val trimmed = searchQuery.trim()
        val normalized = trimmed.lowercase()

        val nameDeferred = async {
            runCatching {
                db.collection("users")
                    .orderBy("displayNameLower")
                    .startAt(normalized)
                    .endAt(normalized + "\uf8ff")
                    .limit(25)
                    .get().await()
                    .documents
            }
        }
        val emailDeferred = async {
            runCatching {
                db.collection("users")
                    .orderBy("emailLower")
                    .startAt(normalized)
                    .endAt(normalized + "\uf8ff")
                    .limit(25)
                    .get().await()
                    .documents
            }
        }
        val uidDeferred = async {
            runCatching {
                db.collection("users")
                    .whereEqualTo("uid", trimmed)
                    .limit(1)
                    .get().await()
                    .documents
            }
        }
        val docByIdDeferred = async {
            runCatching {
                if (trimmed.length >= 16 && !trimmed.contains(" ")) {
                    val doc = db.collection("users").document(trimmed).get().await()
                    if (doc.exists()) listOf(doc) else emptyList()
                } else {
                    emptyList()
                }
            }
        }
        val directoryDeferred = async {
            runCatching {
                db.collection("users")
                    .limit(200)
                    .get().await()
                    .documents
            }
        }

        val results = listOf(
            nameDeferred.await(),
            emailDeferred.await(),
            uidDeferred.await(),
            docByIdDeferred.await(),
            directoryDeferred.await()
        )

        val anySucceeded = results.any { it.isSuccess }
        if (!anySucceeded) {
            val firstFailure = results.firstNotNullOfOrNull { it.exceptionOrNull() }
            if (firstFailure != null) throw firstFailure
        }

        val dedupedProfiles = linkedMapOf<String, UserProfile>()
        results.forEach { result ->
            result.getOrNull().orEmpty().forEach { doc ->
                val profile = runCatching { doc.toObject(UserProfile::class.java)?.copy(uid = doc.id) }.getOrNull()
                if (profile != null) {
                    profileCache[profile.uid] = profile
                    if (profile.uid != userId && !dedupedProfiles.containsKey(profile.uid)) {
                        dedupedProfiles[profile.uid] = profile
                    }
                }
            }
        }

        rankAndFilterUsers(dedupedProfiles.values.toList(), trimmed)
    }

    suspend fun getSuggestedUsers(limit: Int = 25): List<UserProfile> {
        val userId = auth.currentUser?.uid ?: return emptyList()
        val snapshot = db.collection("users")
            .limit(limit.toLong())
            .get()
            .await()

        return snapshot.documents
            .mapNotNull { doc ->
                runCatching { doc.toObject(UserProfile::class.java)?.copy(uid = doc.id) }.getOrNull()
            }
            .onEach { profileCache[it.uid] = it }
            .filter { it.uid != userId }
            .sortedWith(
                compareByDescending<UserProfile> { it.status == "online" && it.showOnlineStatus }
                    .thenBy { it.displayName.lowercase() }
            )
            .also { suggestedUsersCache = it }
    }

    companion object {
        val instance: ChatRepository by lazy { ChatRepository() }

        private val profileCache = ConcurrentHashMap<String, UserProfile>()
        private val chatsCache = ConcurrentHashMap<String, List<Chat>>()
        private val messagesCache = ConcurrentHashMap<String, List<Message>>()
        @Volatile
        private var suggestedUsersCache: List<UserProfile>? = null
        private val decryptedTextCache = ConcurrentHashMap<String, String>()
        private val decryptedImageCache = ConcurrentHashMap<String, String>()

        private val TOKEN_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}]+")
        private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]")

        fun rankAndFilterUsers(profiles: List<UserProfile>, rawQuery: String): List<UserProfile> {
            val trimmed = rawQuery.trim()
            if (trimmed.isEmpty()) return emptyList()
            val normalized = trimmed.lowercase().replace(Regex("\\s+"), " ")

            return profiles
                .mapNotNull { profile ->
                    val score = scoreUserMatch(profile, trimmed, normalized)
                    if (score > 0) profile to score else null
                }
                .sortedWith(
                    compareByDescending<Pair<UserProfile, Int>> { it.second }
                        .thenByDescending { it.first.status == "online" && it.first.showOnlineStatus }
                        .thenBy { it.first.displayName.lowercase() }
                )
                .map { it.first }
        }

        internal fun scoreUserMatch(profile: UserProfile, rawQuery: String, normalizedQuery: String): Int {
            if (profile.uid == rawQuery) return 1000

            val nameLower = profile.displayNameLower.ifEmpty { profile.displayName.lowercase() }.trim()
            val emailLower = profile.emailLower.ifEmpty { profile.email.lowercase() }.trim()
            val emailLocal = emailLower.substringBefore("@", "")

            if (nameLower == normalizedQuery || emailLower == normalizedQuery || emailLocal == normalizedQuery) {
                return 500
            }

            val words = (nameLower.split(TOKEN_SPLIT_REGEX) + emailLower.split(TOKEN_SPLIT_REGEX))
                .filter { it.isNotEmpty() }
                .distinct()

            if (nameLower.startsWith(normalizedQuery) ||
                emailLower.startsWith(normalizedQuery) ||
                words.any { it.startsWith(normalizedQuery) }
            ) {
                return 300
            }

            if (nameLower.contains(normalizedQuery) || emailLower.contains(normalizedQuery)) {
                return 200
            }

            val compactQuery = normalizedQuery.replace(NON_ALNUM_REGEX, "")
            val compactName = nameLower.replace(NON_ALNUM_REGEX, "")
            val compactEmailLocal = emailLocal.replace(NON_ALNUM_REGEX, "")
            if (compactQuery.length >= 2 &&
                (compactName.contains(compactQuery) || compactEmailLocal.contains(compactQuery))
            ) {
                return 160
            }

            val queryTokens = normalizedQuery.split(TOKEN_SPLIT_REGEX).filter { it.isNotEmpty() }
            if (queryTokens.size > 1) {
                val allTokensMatch = queryTokens.all { qToken ->
                    nameLower.contains(qToken) ||
                        emailLower.contains(qToken) ||
                        words.any { word -> isFuzzyTokenMatch(qToken, word) }
                }
                if (allTokensMatch) return 140
            }

            if (queryTokens.isNotEmpty() && queryTokens.all { qToken ->
                    words.any { word -> isFuzzyTokenMatch(qToken, word) }
                }
            ) {
                return 90
            }

            return 0
        }

        private fun isFuzzyTokenMatch(queryToken: String, targetWord: String): Boolean {
            if (targetWord.contains(queryToken)) return true
            if (queryToken.length < 3) return false
            val maxDist = if (queryToken.length >= 6) 2 else 1
            if (kotlin.math.abs(queryToken.length - targetWord.length) > maxDist) {
                // Also check prefix of targetWord of same length (for typing partial word with 1 typo)
                if (targetWord.length >= queryToken.length) {
                    val prefix = targetWord.take(queryToken.length)
                    if (editDistance(queryToken, prefix) <= maxDist) return true
                }
                return false
            }
            return editDistance(queryToken, targetWord) <= maxDist
        }

        internal fun editDistance(a: String, b: String): Int {
            if (a == b) return 0
            if (a.isEmpty()) return b.length
            if (b.isEmpty()) return a.length

            var prev = IntArray(b.length + 1) { it }
            var curr = IntArray(b.length + 1)
            for (i in 1..a.length) {
                curr[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    curr[j] = minOf(
                        curr[j - 1] + 1,
                        prev[j] + 1,
                        prev[j - 1] + cost
                    )
                }
                val tmp = prev
                prev = curr
                curr = tmp
            }
            return prev[b.length]
        }
    }

    suspend fun createChat(otherUserId: String): String {
        val userId = auth.currentUser?.uid ?: throw Exception("Not authenticated")

        val existing = db.collection("chats")
            .whereArrayContains("participants", userId)
            .get().await()
            .documents.find {
                val participants = (it.get("participants") as? List<*>)
                    ?.mapNotNull { id -> id as? String }
                participants?.contains(otherUserId) == true && participants.size == 2
            }

        if (existing != null) return existing.id

        val chatData = hashMapOf(
            "participants" to listOf(userId, otherUserId),
            "unreadCount" to mapOf(userId to 0L, otherUserId to 0L),
            "lastReadAt" to mapOf(userId to com.google.firebase.Timestamp.now(), otherUserId to com.google.firebase.Timestamp.now()),
            "createdAt" to com.google.firebase.Timestamp.now(),
            "updatedAt" to com.google.firebase.Timestamp.now()
        )
        return db.collection("chats").add(chatData).await().id
    }

    suspend fun ensureUserDocument(user: FirebaseUser) = withContext(Dispatchers.IO + NonCancellable) {
        runCatching {
            val userRef = db.collection("users").document(user.uid)
            val snapshot = userRef.get().await()
            val displayName = user.displayName ?: "User"
            val email = user.email ?: ""
            val now = Timestamp.now()
            val identityKeyPair = KeyManager.getOrCreateIdentityKeyPair(user.uid)
            val publicKeyB64 = identityKeyPair?.let { E2eeCrypto.encodePublicKey(it.public) } ?: ""

            val userMap = mutableMapOf<String, Any>(
                "uid" to user.uid,
                "displayName" to displayName,
                "displayNameLower" to displayName.lowercase(),
                "email" to email,
                "emailLower" to email.lowercase(),
                "photoURL" to (user.photoUrl?.toString() ?: ""),
                "status" to "online",
                "lastSeen" to now
            )
            if (publicKeyB64.isNotBlank()) {
                userMap["publicKey"] = publicKeyB64
            }
            if (!snapshot.exists()) {
                userMap["createdAt"] = now
                userMap["showOnlineStatus"] = true
            }
            userRef.set(userMap, SetOptions.merge()).await()
            val cached = profileCache[user.uid]
            profileCache[user.uid] = UserProfile(
                uid = user.uid,
                displayName = displayName,
                displayNameLower = displayName.lowercase(),
                email = email,
                emailLower = email.lowercase(),
                photoURL = user.photoUrl?.toString() ?: "",
                publicKey = publicKeyB64.ifBlank { cached?.publicKey ?: "" },
                status = "online",
                showOnlineStatus = cached?.showOnlineStatus ?: (snapshot.getBoolean("showOnlineStatus") ?: true),
                lastSeen = now
            )
        }.onFailure { e ->
            Log.e("ChatRepository", "Error ensuring user document", e)
        }
    }

    suspend fun updateOnlineStatus(isOnline: Boolean) {
        val userId = auth.currentUser?.uid ?: return
        runCatching {
            db.collection("users").document(userId).set(
                mapOf(
                    "status" to if (isOnline) "online" else "offline",
                    "lastSeen" to Timestamp.now()
                ),
                SetOptions.merge()
            ).await()
        }.onFailure { e ->
            Log.e("ChatRepository", "Error updating online status", e)
        }
    }

    suspend fun updateShowOnlineStatus(show: Boolean) {
        val userId = auth.currentUser?.uid ?: return
        runCatching {
            db.collection("users").document(userId).set(
                mapOf("showOnlineStatus" to show),
                SetOptions.merge()
            ).await()
        }.onFailure { e ->
            Log.e("ChatRepository", "Error updating showOnlineStatus", e)
        }
    }

    fun getUserProfile(userId: String): Flow<UserProfile?> = callbackFlow {
        if (userId.isBlank()) {
            trySend(null)
            close()
            return@callbackFlow
        }
        profileCache[userId]?.let { trySend(it) }
        val listener = db.collection("users").document(userId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener
                val profile = snapshot?.let { doc ->
                    runCatching { doc.toObject(UserProfile::class.java)?.copy(uid = doc.id) }.getOrNull()
                }
                if (profile != null) {
                    profileCache[userId] = profile
                }
                trySend(profile)
            }
        awaitClose { listener.remove() }
    }

    fun getTypingStatus(chatId: String, userId: String): Flow<Boolean> = callbackFlow {
        val listener = db.collection("chats").document(chatId).collection("typing").document(userId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener
                val status = snapshot?.let { doc ->
                    runCatching { doc.toObject(TypingStatus::class.java) }.getOrNull()
                }
                trySend(status?.isTyping ?: false)
            }
        awaitClose { listener.remove() }
    }

    suspend fun setTypingStatus(chatId: String, isTyping: Boolean) {
        val userId = auth.currentUser?.uid ?: return
        runCatching {
            db.collection("chats").document(chatId).collection("typing").document(userId).set(
                hashMapOf(
                    "isTyping" to isTyping,
                    "updatedAt" to Timestamp.now()
                )
            ).await()
        }.onFailure { e ->
            Log.e("ChatRepository", "Error updating typing status", e)
        }
    }
}
