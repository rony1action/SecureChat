package com.securechat.app.data.repository

import android.util.Log
import com.securechat.app.crypto.E2eeCrypto
import com.securechat.app.crypto.KeyManager
import com.securechat.app.data.FirebaseConfig
import com.securechat.app.data.model.*
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.PersistentCacheSettings
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flatMapLatest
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

    private val keyRevisionFlow = MutableStateFlow(0)
    private val backupSyncErrorFlow = MutableStateFlow<String?>(null)

    fun observeBackupSyncError(): StateFlow<String?> = backupSyncErrorFlow.asStateFlow()

    private fun notifyKeysChanged() {
        chatsCache.clear()
        messagesCache.clear()
        decryptedTextCache.clear()
        decryptedImageCache.clear()
        decryptedReactionCache.clear()
        decryptedReplyCache.clear()
        keyRevisionFlow.value += 1
    }

    fun getCurrentUser() = auth.currentUser

    fun newMessageId(chatId: String): String =
        db.collection("chats").document(chatId.ifBlank { NEW_CHAT_ID }).collection("messages").document().id

    fun getCachedChats(userId: String): List<Chat>? = chatsCache[userId]

    fun getCachedMessages(chatId: String): List<Message>? = messagesCache[chatId]

    fun getCachedUserProfile(userId: String): UserProfile? = profileCache[userId]

    fun getCachedDirectoryUsers(): List<UserProfile>? = directoryUsersCache

    fun getOwnPublicKeyBase64(): String? {
        val uid = auth.currentUser?.uid ?: return null
        return profileCache[uid]?.publicKey?.takeIf { it.isNotBlank() }
            ?: KeyManager.getCachedPublicKeyBase64(uid)
    }

    fun clearSessionCaches() {
        chatsCache.clear()
        messagesCache.clear()
        profileCache.clear()
        directoryUsersCache = null
        decryptedTextCache.clear()
        decryptedImageCache.clear()
        decryptedReactionCache.clear()
        decryptedReplyCache.clear()
        backupSyncErrorFlow.value = null
        KeyManager.clearMemoryKeys()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun getChats(): Flow<List<Chat>> = keyRevisionFlow.flatMapLatest {
        callbackFlow {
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
                    launch(Dispatchers.Default) {
                        val chats = snapshot?.documents?.map { doc ->
                            async {
                                runCatching { doc.toChat(userId) }
                                    .onFailure { e ->
                                        if (e is CancellationException) throw e
                                        Log.e("ChatRepository", "Error parsing chat ${doc.id}", e)
                                    }
                                    .getOrNull()
                            }
                        }?.awaitAll()?.filterNotNull()
                            ?.sortedByDescending {
                                it.lastActivityAt.seconds * 1_000_000_000L + it.lastActivityAt.nanoseconds
                            }
                            ?: emptyList()
                        chatsCache[userId] = chats
                        trySend(chats)
                    }
                }
            awaitClose { listener.remove() }
        }
    }

    private suspend fun DocumentSnapshot.toChat(userId: String): Chat? {
        val participants = get("participants") as? List<*> ?: return null
        val participantIds = participants.mapNotNull { it as? String }
        if (participantIds.isEmpty()) return null

        val legacyLastMessageId = getString("lastMessageId").orEmpty()
        var parsedLastMessage = parseLastMessage(
            raw = get("lastMessage") as? Map<*, *>,
            fallbackId = legacyLastMessageId
        )

        if (parsedLastMessage == null ||
            (E2eeCrypto.isCiphertext(parsedLastMessage.text) && parsedLastMessage.id.isBlank())
        ) {
            val latestDoc = runCatching {
                db.collection("chats").document(id).collection("messages")
                    .orderBy("timestamp", Query.Direction.DESCENDING)
                    .limit(1)
                    .get().await()
                    .documents.firstOrNull()
            }.getOrNull()

            if (latestDoc != null) {
                parsedLastMessage = lastMessageFromMessageDoc(latestDoc) ?: parsedLastMessage
            }
        }

        // Only hide truly empty ghost chats that have neither lastMessage nor any messages.
        val resolvedLastMessage = parsedLastMessage ?: return null

        val unreadCountRaw = get("unreadCount") as? Map<*, *> ?: emptyMap<Any, Any>()
        val resolvedUnreadCount = unreadCountRaw.entries
            .mapNotNull { (key, value) ->
                val userKey = key as? String ?: return@mapNotNull null
                val count = (value as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
                userKey to count
            }
            .toMap()

        val otherUserId = participantIds.find { it != userId } ?: userId
        val decryptedLastMessage = decryptLastMessage(id, resolvedLastMessage, userId, otherUserId)

        return Chat(
            id = id,
            participants = participantIds,
            lastMessage = decryptedLastMessage,
            unreadCount = resolvedUnreadCount,
            createdAt = parseFlexibleTimestamp(get("createdAt"))
                ?: parseFlexibleTimestamp(get("updatedAt"))
                ?: resolvedLastMessage.timestamp
        )
    }

    private fun lastMessageFromMessageDoc(doc: DocumentSnapshot): LastMessage? {
        val text = doc.getString("text") ?: ""
        val imageUrl = doc.getString("imageUrl")
        val senderId = doc.getString("senderId") ?: ""
        if (text.isBlank() && imageUrl.isNullOrBlank() && senderId.isBlank()) return null

        val resolvedText = if (text.isBlank() && !imageUrl.isNullOrBlank() && !E2eeCrypto.isCiphertext(imageUrl)) {
            "\uD83D\uDCF7 Image"
        } else if (text.isBlank() && !imageUrl.isNullOrBlank()) {
            imageUrl
        } else {
            text
        }
        return LastMessage(
            id = doc.id,
            text = resolvedText,
            senderId = senderId,
            timestamp = parseFlexibleTimestamp(doc.get("timestamp")) ?: Timestamp.now(),
            status = doc.getString("status") ?: "sent",
            senderPublicKey = doc.getString("senderPublicKey") ?: "",
            recipientPublicKey = doc.getString("recipientPublicKey") ?: ""
        )
    }

    private suspend fun resolvePeerPublicKey(otherUserId: String, forceRefresh: Boolean = false): String {
        if (otherUserId.isBlank()) return ""
        if (!forceRefresh) {
            profileCache[otherUserId]?.publicKey?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return runCatching {
            val doc = db.collection("users").document(otherUserId).get().await()
            val profile = doc.toUserProfileSafe()
            if (profile != null) {
                profileCache[otherUserId] = profile
            }
            profile?.publicKey ?: ""
        }.getOrDefault("")
    }

    private suspend fun decryptLastMessage(
        chatId: String,
        lastMessage: LastMessage,
        myUid: String,
        otherUserId: String
    ): LastMessage {
        if (!E2eeCrypto.isCiphertext(lastMessage.text)) {
            return lastMessage
        }
        val expectedMyPub = if (lastMessage.senderId == myUid) {
            lastMessage.senderPublicKey
        } else {
            lastMessage.recipientPublicKey
        }
        val initialPeerKey = if (lastMessage.senderId == myUid) {
            lastMessage.recipientPublicKey.ifBlank { resolvePeerPublicKey(otherUserId) }
        } else {
            lastMessage.senderPublicKey.ifBlank { resolvePeerPublicKey(otherUserId) }
        }
        val aad = E2eeCrypto.buildAad(chatId, lastMessage.id, lastMessage.senderId)
        val initialKey = KeyManager.getOrDeriveConversationKey(
            myUid = myUid,
            otherUid = otherUserId,
            peerPublicKeyB64 = initialPeerKey,
            expectedMyPublicKeyB64 = expectedMyPub
        )
        var decrypted = initialKey?.let { E2eeCrypto.decrypt(lastMessage.text, it, aad) }

        if (decrypted == null) {
            KeyManager.invalidateDerivedKeyCache(myUid)
            val freshPeerKey = if (lastMessage.senderId == myUid) {
                lastMessage.recipientPublicKey.ifBlank { resolvePeerPublicKey(otherUserId, forceRefresh = true) }
            } else {
                lastMessage.senderPublicKey.ifBlank { resolvePeerPublicKey(otherUserId, forceRefresh = true) }
            }
            val retryKey = KeyManager.getOrDeriveConversationKey(
                myUid = myUid,
                otherUid = otherUserId,
                peerPublicKeyB64 = freshPeerKey,
                expectedMyPublicKeyB64 = expectedMyPub
            )
            decrypted = retryKey?.let { E2eeCrypto.decrypt(lastMessage.text, it, aad) }
            if (decrypted == null && freshPeerKey.isNotBlank()) {
                for (candidatePriv in KeyManager.getAllCandidatePrivateKeys(myUid)) {
                    val candidateKey = E2eeCrypto.deriveConversationKey(
                        myPrivateKey = candidatePriv,
                        peerPublicKeyBase64 = freshPeerKey,
                        uidA = myUid,
                        uidB = otherUserId
                    )
                    val attempt = candidateKey?.let { E2eeCrypto.decrypt(lastMessage.text, it, aad) }
                    if (attempt != null) {
                        decrypted = attempt
                        break
                    }
                }
            }
        }

        val displayText = when {
            decrypted == null && E2eeCrypto.isCiphertext(lastMessage.text) -> ""
            decrypted?.startsWith("data:image/") == true -> "\uD83D\uDCF7 Image"
            else -> decrypted ?: lastMessage.text
        }
        return lastMessage.copy(
            text = displayText,
            isDecryptionFailed = decrypted == null && E2eeCrypto.isCiphertext(lastMessage.text)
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
        val replyIsCipher = E2eeCrypto.isCiphertext(message.replyToText)
        val reactionsHaveCipher = message.reactions.values.any { E2eeCrypto.isCiphertext(it) }
        if (!textIsCipher && !imageIsCipher && !replyIsCipher && !reactionsHaveCipher) {
            return message
        }

        val effectiveOtherUid = otherUserId.ifBlank { myUid }
        val expectedMyPub = if (message.senderId == myUid) {
            message.senderPublicKey
        } else {
            message.recipientPublicKey
        }
        val initialPeerKey = if (message.senderId == myUid) {
            message.recipientPublicKey.ifBlank { resolvePeerPublicKey(effectiveOtherUid) }
        } else {
            message.senderPublicKey.ifBlank { resolvePeerPublicKey(effectiveOtherUid) }
        }

        val aad = E2eeCrypto.buildAad(chatId, message.id, message.senderId)
        var secretKey = KeyManager.getOrDeriveConversationKey(
            myUid = myUid,
            otherUid = effectiveOtherUid,
            peerPublicKeyB64 = initialPeerKey,
            expectedMyPublicKeyB64 = expectedMyPub
        )

        var failed = false
        val plainText = if (textIsCipher) {
            val cacheKey = "$myUid|txt|${message.id}|${message.text.hashCode()}"
            decryptedTextCache[cacheKey] ?: run {
                var dec = secretKey?.let { E2eeCrypto.decrypt(message.text, it, aad) }
                if (dec == null) {
                    KeyManager.invalidateDerivedKeyCache(myUid)
                    val refreshedPeerKey = if (message.senderId == myUid) {
                        message.recipientPublicKey.ifBlank { resolvePeerPublicKey(effectiveOtherUid, forceRefresh = true) }
                    } else {
                        message.senderPublicKey.ifBlank { resolvePeerPublicKey(effectiveOtherUid, forceRefresh = true) }
                    }
                    secretKey = KeyManager.getOrDeriveConversationKey(
                        myUid = myUid,
                        otherUid = effectiveOtherUid,
                        peerPublicKeyB64 = refreshedPeerKey,
                        expectedMyPublicKeyB64 = expectedMyPub
                    )
                    dec = secretKey?.let { E2eeCrypto.decrypt(message.text, it, aad) }
                    if (dec == null && refreshedPeerKey.isNotBlank()) {
                        for (candidatePriv in KeyManager.getAllCandidatePrivateKeys(myUid)) {
                            val candidateKey = E2eeCrypto.deriveConversationKey(
                                myPrivateKey = candidatePriv,
                                peerPublicKeyBase64 = refreshedPeerKey,
                                uidA = myUid,
                                uidB = effectiveOtherUid
                            )
                            val attempt = candidateKey?.let { E2eeCrypto.decrypt(message.text, it, aad) }
                            if (attempt != null) {
                                secretKey = candidateKey
                                dec = attempt
                                break
                            }
                        }
                    }
                }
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
                var dec = secretKey?.let { E2eeCrypto.decrypt(rawImage, it, aad) }
                if (dec == null) {
                    KeyManager.invalidateDerivedKeyCache(myUid)
                    val refreshedPeerKey = if (message.senderId == myUid) {
                        message.recipientPublicKey.ifBlank { resolvePeerPublicKey(effectiveOtherUid, forceRefresh = true) }
                    } else {
                        message.senderPublicKey.ifBlank { resolvePeerPublicKey(effectiveOtherUid, forceRefresh = true) }
                    }
                    secretKey = KeyManager.getOrDeriveConversationKey(
                        myUid = myUid,
                        otherUid = effectiveOtherUid,
                        peerPublicKeyB64 = refreshedPeerKey,
                        expectedMyPublicKeyB64 = expectedMyPub
                    )
                    dec = secretKey?.let { E2eeCrypto.decrypt(rawImage, it, aad) }
                    if (dec == null && refreshedPeerKey.isNotBlank()) {
                        for (candidatePriv in KeyManager.getAllCandidatePrivateKeys(myUid)) {
                            val candidateKey = E2eeCrypto.deriveConversationKey(
                                myPrivateKey = candidatePriv,
                                peerPublicKeyBase64 = refreshedPeerKey,
                                uidA = myUid,
                                uidB = effectiveOtherUid
                            )
                            val attempt = candidateKey?.let { E2eeCrypto.decrypt(rawImage, it, aad) }
                            if (attempt != null) {
                                secretKey = candidateKey
                                dec = attempt
                                break
                            }
                        }
                    }
                }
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

        val rawReply = message.replyToText
        val plainReplyText = if (!rawReply.isNullOrBlank() && replyIsCipher) {
            val replyCacheKey = "$myUid|rpl|${message.id}|${rawReply.hashCode()}"
            decryptedReplyCache[replyCacheKey] ?: run {
                var dec = secretKey?.let { E2eeCrypto.decrypt(rawReply, it, aad) }
                if (dec == null) {
                    val refreshedPeerKey = if (message.senderId == myUid) {
                        message.recipientPublicKey.ifBlank { resolvePeerPublicKey(effectiveOtherUid, forceRefresh = true) }
                    } else {
                        message.senderPublicKey.ifBlank { resolvePeerPublicKey(effectiveOtherUid, forceRefresh = true) }
                    }
                    secretKey = KeyManager.getOrDeriveConversationKey(
                        myUid = myUid,
                        otherUid = effectiveOtherUid,
                        peerPublicKeyB64 = refreshedPeerKey,
                        expectedMyPublicKeyB64 = expectedMyPub
                    )
                    dec = secretKey?.let { E2eeCrypto.decrypt(rawReply, it, aad) }
                    if (dec == null && refreshedPeerKey.isNotBlank()) {
                        for (candidatePriv in KeyManager.getAllCandidatePrivateKeys(myUid)) {
                            val candidateKey = E2eeCrypto.deriveConversationKey(
                                myPrivateKey = candidatePriv,
                                peerPublicKeyBase64 = refreshedPeerKey,
                                uidA = myUid,
                                uidB = effectiveOtherUid
                            )
                            val attempt = candidateKey?.let { E2eeCrypto.decrypt(rawReply, it, aad) }
                            if (attempt != null) {
                                secretKey = candidateKey
                                dec = attempt
                                break
                            }
                        }
                    }
                }
                if (dec != null) {
                    decryptedReplyCache[replyCacheKey] = dec
                    dec
                } else {
                    ""
                }
            }
        } else {
            rawReply
        }

        val plainReactions = if (!reactionsHaveCipher) {
            message.reactions
        } else {
            var activeKey: javax.crypto.SecretKey? = null
            message.reactions.mapNotNull { (reactorUid, rawVal) ->
                if (!E2eeCrypto.isCiphertext(rawVal)) {
                    if (MessageReaction.fromKey(rawVal) != null) reactorUid to rawVal else null
                } else {
                    val rxCacheKey = "$myUid|rx|${message.id}|$reactorUid|${rawVal.hashCode()}"
                    val cached = decryptedReactionCache[rxCacheKey]
                    if (cached != null) {
                        reactorUid to cached
                    } else {
                        val rxAad = E2eeCrypto.buildReactionAad(chatId, message.id, reactorUid)
                        var dec = secretKey?.let { E2eeCrypto.decrypt(rawVal, it, rxAad) }
                        if (dec == null) {
                            if (activeKey == null) {
                                val currentPeerPub = resolvePeerPublicKey(effectiveOtherUid, forceRefresh = true)
                                if (currentPeerPub.isNotBlank()) {
                                    activeKey = KeyManager.getOrDeriveConversationKey(
                                        myUid = myUid,
                                        otherUid = effectiveOtherUid,
                                        peerPublicKeyB64 = currentPeerPub,
                                        expectedMyPublicKeyB64 = ""
                                    )
                                }
                            }
                            dec = activeKey?.let { E2eeCrypto.decrypt(rawVal, it, rxAad) }
                        }
                        if (dec != null && MessageReaction.fromKey(dec) != null) {
                            decryptedReactionCache[rxCacheKey] = dec
                            reactorUid to dec
                        } else {
                            null
                        }
                    }
                }
            }.toMap()
        }

        return message.copy(
            text = plainText,
            imageUrl = plainImage,
            replyToText = plainReplyText,
            reactions = plainReactions,
            isDecryptionFailed = failed
        )
    }

    /** Firestore map values are often [Long] or [Integer]; never use `as? Long` alone. */
    private fun parseFirestoreLong(value: Any?): Long =
        (value as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L

    @OptIn(ExperimentalCoroutinesApi::class)
    fun getMessages(
        chatId: String,
        otherUserIdHint: String = "",
        pageSize: Int = DEFAULT_MESSAGE_PAGE_SIZE
    ): Flow<List<Message>> = keyRevisionFlow.flatMapLatest {
        callbackFlow {
            if (chatId.isBlank() || chatId == NEW_CHAT_ID) {
                trySend(emptyList())
                awaitClose { }
                return@callbackFlow
            }
            var decryptJob: Job? = null
            val listener = db.collection("chats").document(chatId).collection("messages")
                .orderBy("timestamp", Query.Direction.ASCENDING)
                .limitToLast(pageSize.coerceAtLeast(1).toLong())
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        Log.e("ChatRepository", "Error fetching messages", error)
                        close(error)
                        return@addSnapshotListener
                    }
                    val rawMessages = snapshot?.documents?.mapNotNull { doc ->
                        doc.toMessageSafe()
                    } ?: emptyList()

                    decryptJob?.cancel()
                    decryptJob = launch(Dispatchers.Default) {
                        val myUid = auth.currentUser?.uid.orEmpty()
                        val resolvedOtherUid = otherUserIdHint.ifBlank {
                            chatsCache[myUid]?.find { it.id == chatId }?.participants?.find { it != myUid }
                                ?: rawMessages.firstOrNull { it.senderId != myUid }?.senderId
                                ?: runCatching {
                                    val chatDoc = db.collection("chats").document(chatId).get().await()
                                    (chatDoc.get("participants") as? List<*>)
                                        ?.mapNotNull { it as? String }
                                        ?.find { it != myUid }
                                }.getOrNull()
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
    }

    suspend fun loadOlderMessagesBefore(
        chatId: String,
        beforeTimestamp: Timestamp,
        otherUserIdHint: String = "",
        pageSize: Int = DEFAULT_MESSAGE_PAGE_SIZE
    ): Pair<List<Message>, Boolean> = withContext(Dispatchers.IO) {
        if (chatId.isBlank() || chatId == NEW_CHAT_ID) return@withContext emptyList<Message>() to false
        val snapshot = db.collection("chats").document(chatId).collection("messages")
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .whereLessThan("timestamp", beforeTimestamp)
            .limit(pageSize.coerceAtLeast(1).toLong())
            .get()
            .await()

        val rawAscending = snapshot.documents
            .mapNotNull { it.toMessageSafe() }
            .asReversed()
        if (rawAscending.isEmpty()) {
            return@withContext emptyList<Message>() to false
        }

        val myUid = auth.currentUser?.uid.orEmpty()
        val resolvedOtherUid = otherUserIdHint.ifBlank {
            chatsCache[myUid]?.find { it.id == chatId }?.participants?.find { it != myUid }
                ?: rawAscending.firstOrNull { it.senderId != myUid }?.senderId
                ?: myUid
        }
        val decrypted = rawAscending.map { msg ->
            decryptMessage(chatId, msg, myUid, resolvedOtherUid)
        }
        val hasMore = snapshot.documents.size >= pageSize
        decrypted to hasMore
    }

    suspend fun sendMessageOrThrow(
        chatId: String,
        otherUserIdHint: String = "",
        text: String,
        imageUrl: String? = null,
        messageId: String? = null,
        replyToMessage: Message? = null
    ): String = withContext(Dispatchers.IO + NonCancellable) {
        val userId = auth.currentUser?.uid ?: throw IllegalStateException("Not authenticated")

        val resolvedExistingId = if (chatId == NEW_CHAT_ID) {
            findExistingChatId(otherUserIdHint)
        } else {
            chatId
        }
        val isCreatingChat = resolvedExistingId == null
        val chatRef = if (resolvedExistingId != null) {
            db.collection("chats").document(resolvedExistingId)
        } else {
            db.collection("chats").document()
        }
        val targetChatId = chatRef.id

        val otherUserId = if (!isCreatingChat) {
            val chatDoc = chatRef.get().await()
            val participants = (chatDoc.get("participants") as? List<*>)
                ?.mapNotNull { it as? String }
                ?: emptyList()
            participants.find { it != userId } ?: otherUserIdHint
        } else {
            require(otherUserIdHint.isNotBlank() && otherUserIdHint != userId) {
                "Invalid recipient for new chat"
            }
            otherUserIdHint
        }

        val effectiveMsgId = messageId?.takeIf { it.isNotBlank() }
            ?: chatRef.collection("messages").document().id
        val messageRef = chatRef.collection("messages").document(effectiveMsgId)
        val timestamp = Timestamp.now()

        // Encrypt message payloads when local rotated keypair and peer public key are present.
        val identity = KeyManager.getOrCreateIdentityKeyPair(uid = userId)
        val myPubKey = identity?.let { E2eeCrypto.encodePublicKey(it.public) } ?: ""
        val effectiveOtherId = otherUserId.ifBlank { userId }
        val peerPubKey = if (myPubKey.isNotBlank()) resolvePeerPublicKey(effectiveOtherId) else ""
        val sharedKey = if (identity != null && peerPubKey.isNotBlank()) {
            KeyManager.getOrDeriveConversationKey(
                myUid = userId,
                otherUid = effectiveOtherId,
                peerPublicKeyB64 = peerPubKey,
                expectedMyPublicKeyB64 = myPubKey
            )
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
        val wireReplyText: String?
        val replyPlainSnippet = replyToMessage?.let { target ->
            when {
                target.isDecryptionFailed -> ""
                target.text.isNotBlank() -> target.text.trim().take(240)
                else -> ""
            }
        }
        if (sharedKey != null && myPubKey.isNotBlank() && peerPubKey.isNotBlank()) {
            val aad = E2eeCrypto.buildAad(targetChatId, effectiveMsgId, userId)
            wireText = if (text.isNotEmpty()) E2eeCrypto.encrypt(text, sharedKey, aad) else ""
            wireImage = imageUrl?.let { E2eeCrypto.encrypt(it, sharedKey, aad) }
            wireLastText = E2eeCrypto.encrypt(previewPlain, sharedKey, aad)
            wireReplyText = if (!replyPlainSnippet.isNullOrBlank()) {
                E2eeCrypto.encrypt(replyPlainSnippet, sharedKey, aad)
            } else {
                null
            }

            // Seed decrypted caches immediately so local snapshot echoes never re-decrypt.
            if (text.isNotEmpty()) {
                decryptedTextCache["$userId|txt|$effectiveMsgId|${wireText.hashCode()}"] = text
            }
            if (imageUrl != null && wireImage != null) {
                decryptedImageCache["$userId|img|$effectiveMsgId|${wireImage.hashCode()}"] = imageUrl
            }
            if (!replyPlainSnippet.isNullOrBlank() && wireReplyText != null) {
                decryptedReplyCache["$userId|rpl|$effectiveMsgId|${wireReplyText.hashCode()}"] = replyPlainSnippet
            }
        } else {
            wireText = text
            wireImage = imageUrl
            wireLastText = previewPlain
            wireReplyText = replyPlainSnippet?.takeIf { it.isNotBlank() }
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
        if (replyToMessage != null && replyToMessage.id.isNotBlank()) {
            messageData["replyToMessageId"] = replyToMessage.id
            messageData["replyToSenderId"] = replyToMessage.senderId
            messageData["replyToHasImage"] = (replyToMessage.imageUrl != null)
            if (!wireReplyText.isNullOrBlank()) {
                messageData["replyToText"] = wireReplyText
            }
        }
        if (useE2ee) {
            messageData["senderPublicKey"] = myPubKey
            messageData["recipientPublicKey"] = peerPubKey
        }

        val lastMessageData = hashMapOf<String, Any>(
            "id" to effectiveMsgId,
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

        if (isCreatingChat) {
            // Firestore rules check get(.../chats/$(chatId)).data.participants on /messages,
            // so the parent chat document must be committed before writing the first message.
            val chatCreateData = hashMapOf<String, Any>(
                "participants" to listOf(userId, otherUserId),
                "unreadCount" to mapOf(userId to 0L, otherUserId to 0L),
                "lastReadAt" to mapOf(userId to timestamp, otherUserId to timestamp),
                "createdAt" to timestamp,
                "updatedAt" to timestamp
            )
            chatRef.set(chatCreateData).await()
        }

        try {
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
        } catch (e: Exception) {
            if (isCreatingChat) {
                runCatching { chatRef.delete().await() }
            }
            throw e
        }
        targetChatId
    }

    suspend fun markMessagesAsSeen(chatId: String) = withContext(Dispatchers.IO + NonCancellable) {
        if (chatId.isBlank() || chatId == NEW_CHAT_ID) return@withContext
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

            val lastMsg = chatDoc.get("lastMessage") as? Map<*, *>
            val lastMessageFromOtherUnseen = lastMsg != null &&
                lastMsg["senderId"] == otherUserId &&
                (lastMsg["status"] as? String ?: "sent") != "seen"

            if (unreadFromMap == 0L && !lastMessageFromOtherUnseen) {
                return@withContext
            }

            // Bounded query only runs when unreadCount or lastMessage indicates unseen messages.
            val unseenFromOther = chatRef.collection("messages")
                .whereNotEqualTo("status", "seen")
                .limit(200)
                .get().await()
                .documents
                .filter { doc -> doc.getString("senderId") == otherUserId }

            val headerBatch = db.batch()
            val seenAt = Timestamp.now()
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

    fun observeDirectoryUsers(limit: Int = 300): Flow<List<UserProfile>> = callbackFlow {
        val currentUid = auth.currentUser?.uid
        if (currentUid == null) {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        directoryUsersCache?.let { cached ->
            trySend(cached.filter { it.uid != currentUid })
        }
        val listener = db.collection("users")
            .limit(limit.toLong())
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e("ChatRepository", "Error observing directory users", error)
                    close(error)
                    return@addSnapshotListener
                }
                val users = snapshot?.documents
                    ?.mapNotNull { doc -> doc.toUserProfileSafe() }
                    ?.onEach { profileCache[it.uid] = it }
                    .orEmpty()
                directoryUsersCache = users
                trySend(users.filter { it.uid != currentUid })
            }
        awaitClose { listener.remove() }
    }.buffer(Channel.UNLIMITED)

    companion object {
        const val NEW_CHAT_ID = "__new__"
        const val DEFAULT_MESSAGE_PAGE_SIZE = 50
        val instance: ChatRepository by lazy { ChatRepository() }

        internal fun mergePaginatedMessages(
            older: List<Message>,
            latest: List<Message>
        ): List<Message> {
            if (older.isEmpty()) return latest
            if (latest.isEmpty()) return older
            val byId = LinkedHashMap<String, Message>(older.size + latest.size)
            older.forEach { if (it.id.isNotBlank()) byId[it.id] = it }
            latest.forEach { if (it.id.isNotBlank()) byId[it.id] = it }
            return byId.values.sortedWith(
                compareBy<Message> { it.timestamp.seconds }
                    .thenBy { it.timestamp.nanoseconds }
                    .thenBy { it.id }
            )
        }

        private val profileCache = ConcurrentHashMap<String, UserProfile>()
        private val chatsCache = ConcurrentHashMap<String, List<Chat>>()
        private val messagesCache = ConcurrentHashMap<String, List<Message>>()
        @Volatile
        private var directoryUsersCache: List<UserProfile>? = null
        private val decryptedTextCache = ConcurrentHashMap<String, String>()
        private val decryptedImageCache = ConcurrentHashMap<String, String>()
        private val decryptedReactionCache = ConcurrentHashMap<String, String>()
        private val decryptedReplyCache = ConcurrentHashMap<String, String>()

        private val TOKEN_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}]+")
        private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]")

        internal data class ChatCandidate(
            val id: String,
            val hasLastMessage: Boolean,
            val activityMillis: Long
        )

        internal fun pickPreferredChatId(candidates: List<ChatCandidate>): String? =
            candidates
                .sortedWith(
                    compareByDescending<ChatCandidate> { it.hasLastMessage }
                        .thenByDescending { it.activityMillis }
                )
                .firstOrNull()
                ?.id

        internal fun parseLastMessage(raw: Map<*, *>?, fallbackId: String = ""): LastMessage? {
            if (raw == null) return null

            val msgId = (raw["id"] as? String)?.ifBlank { fallbackId } ?: fallbackId
            val text = raw["text"] as? String ?: ""
            val senderId = raw["senderId"] as? String ?: ""
            val status = raw["status"] as? String ?: "sent"
            val timestamp = parseFlexibleTimestamp(raw["timestamp"]) ?: Timestamp.now()
            val senderPublicKey = raw["senderPublicKey"] as? String ?: ""
            val recipientPublicKey = raw["recipientPublicKey"] as? String ?: ""

            if (text.isBlank() && senderId.isBlank()) return null

            return LastMessage(
                id = msgId,
                text = text,
                senderId = senderId,
                timestamp = timestamp,
                status = status,
                senderPublicKey = senderPublicKey,
                recipientPublicKey = recipientPublicKey
            )
        }

        private fun DocumentSnapshot.toMessageSafe(): Message? {
            if (!exists()) return null
            return parseMessageFromFields(id = id, data = data ?: return null)
        }

        private fun DocumentSnapshot.toUserProfileSafe(): UserProfile? {
            if (!exists()) return null
            return parseUserProfileFromFields(uid = id, data = data ?: return null)
        }

        internal fun parseMessageFromFields(id: String, data: Map<String, Any?>): Message? {
            if (id.isBlank()) return null
            val parsedReactions = (data["reactions"] as? Map<*, *>)?.entries
                ?.mapNotNull { (k, v) ->
                    val reactorUid = k as? String
                    val reactionVal = v as? String
                    if (!reactorUid.isNullOrBlank() &&
                        !reactionVal.isNullOrBlank() &&
                        (MessageReaction.fromKey(reactionVal) != null || E2eeCrypto.isCiphertext(reactionVal))
                    ) {
                        reactorUid to reactionVal
                    } else null
                }?.toMap().orEmpty()
            return Message(
                id = id,
                text = data["text"] as? String ?: "",
                senderId = data["senderId"] as? String ?: "",
                timestamp = parseFlexibleTimestamp(data["timestamp"]) ?: Timestamp.now(),
                status = data["status"] as? String ?: "sent",
                imageUrl = data["imageUrl"] as? String,
                senderPublicKey = data["senderPublicKey"] as? String ?: "",
                recipientPublicKey = data["recipientPublicKey"] as? String ?: "",
                reactions = parsedReactions,
                replyToMessageId = (data["replyToMessageId"] as? String)?.takeIf { it.isNotBlank() },
                replyToSenderId = (data["replyToSenderId"] as? String)?.takeIf { it.isNotBlank() },
                replyToText = (data["replyToText"] as? String)?.takeIf { it.isNotBlank() },
                replyToHasImage = data["replyToHasImage"] as? Boolean ?: false
            )
        }

        internal fun parseCallRecordFromFields(id: String, data: Map<String, Any?>): CallRecord? {
            if (id.isBlank()) return null
            val participants = (data["participants"] as? List<*>)
                ?.mapNotNull { it as? String }
                .orEmpty()
            if (participants.isEmpty()) return null
            val offerMap = data["offer"] as? Map<*, *>
            val answerMap = data["answer"] as? Map<*, *>
            return CallRecord(
                id = id,
                participants = participants,
                callerId = data["callerId"] as? String ?: "",
                calleeId = data["calleeId"] as? String ?: "",
                type = data["type"] as? String ?: "voice",
                status = data["status"] as? String ?: "initiated",
                durationSeconds = (data["durationSeconds"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L,
                timestamp = parseFlexibleTimestamp(data["timestamp"]) ?: Timestamp.now(),
                offerSdp = offerMap?.get("sdp") as? String ?: "",
                answerSdp = answerMap?.get("sdp") as? String ?: ""
            )
        }

        internal fun parseUserProfileFromFields(uid: String, data: Map<String, Any?>): UserProfile? {
            if (uid.isBlank()) return null
            val publicKey = data["publicKey"] as? String ?: ""
            return UserProfile(
                uid = uid,
                displayName = data["displayName"] as? String ?: "",
                email = data["email"] as? String ?: "",
                photoURL = (data["photoURL"] as? String)?.ifBlank { null }
                    ?: (data["photoUrl"] as? String)?.ifBlank { null }
                    ?: "",
                publicKey = publicKey,
                status = data["status"] as? String ?: "offline",
                lastSeen = parseFlexibleTimestamp(data["lastSeen"]) ?: Timestamp.now(),
                showOnlineStatus = data["showOnlineStatus"] as? Boolean ?: true,
                createdAt = parseFlexibleTimestamp(data["createdAt"]) ?: Timestamp.now()
            )
        }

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

            val nameLower = profile.displayName.lowercase().trim()
            val emailLower = profile.email.lowercase().trim()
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

    suspend fun findExistingChatId(otherUserId: String): String? {
        val userId = auth.currentUser?.uid ?: return null
        if (otherUserId.isBlank()) return null

        val cachedCandidates = chatsCache[userId]
            .orEmpty()
            .filter { it.participants.contains(otherUserId) && it.participants.size == 2 }
            .map {
                ChatCandidate(
                    id = it.id,
                    hasLastMessage = it.lastMessage != null,
                    activityMillis = it.lastActivityAt.toDate().time
                )
            }
        pickPreferredChatId(cachedCandidates)?.let { return it }

        val docs = db.collection("chats")
            .whereArrayContains("participants", userId)
            .get().await()
            .documents
            .filter {
                val participants = (it.get("participants") as? List<*>)
                    ?.mapNotNull { id -> id as? String }
                participants?.contains(otherUserId) == true && participants.size == 2
            }

        val remoteCandidates = docs.map { doc ->
            val lastMap = doc.get("lastMessage") as? Map<*, *>
            val activityTs = parseFlexibleTimestamp(lastMap?.get("timestamp"))
                ?: parseFlexibleTimestamp(doc.get("updatedAt"))
                ?: parseFlexibleTimestamp(doc.get("createdAt"))
            ChatCandidate(
                id = doc.id,
                hasLastMessage = lastMap != null,
                activityMillis = activityTs?.toDate()?.time ?: 0L
            )
        }
        return pickPreferredChatId(remoteCandidates)
    }

    class BackupPermissionDeniedException : IllegalStateException("Cloud backup blocked by Firestore security rules")

    class NoRecoveryBackupFoundException : IllegalStateException("No recovery backup found on server")

    class InvalidRecoveryCodeException : IllegalArgumentException("Invalid recovery code")

    private fun privateKeyBackupRef(uid: String) =
        db.collection("users").document(uid).collection("private").document("keyBackup")

    suspend fun ensureUserDocument(user: FirebaseUser) = withContext(Dispatchers.IO + NonCancellable) {
        runCatching {
            val userRef = db.collection("users").document(user.uid)
            val backupRef = privateKeyBackupRef(user.uid)
            val snapshot = userRef.get().await()
            var backupPermissionDenied = false
            val backupSnap = try {
                backupRef.get().await()
            } catch (e: Exception) {
                if ((e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                    backupPermissionDenied = true
                }
                null
            }
            val displayName = user.displayName ?: "User"
            val email = user.email ?: ""
            val now = Timestamp.now()
            val remotePub = snapshot.getString("publicKey") ?: ""
            val privateBackup = backupSnap?.getString("recoveryKeyBackup") ?: ""
            val privateBackupsMap = parseBackupsMap(backupSnap?.get("backups"))
            val legacyTopLevelBackup = snapshot.getString("recoveryKeyBackup") ?: ""
            val existingV2Backup = privateBackup.takeIf { it.startsWith(E2eeCrypto.VAULT_V2_PREFIX) }
                ?: legacyTopLevelBackup.takeIf { it.startsWith(E2eeCrypto.VAULT_V2_PREFIX) }.orEmpty()

            val snapshotPhoto = snapshot.getString("photoURL")?.ifBlank { null }
                ?: snapshot.getString("photoUrl")?.ifBlank { null }
                ?: ""
            val resolvedPhotoUrl = user.photoUrl?.toString()?.takeIf { it.isNotBlank() } ?: snapshotPhoto
            val userMap = mutableMapOf<String, Any>(
                "displayName" to displayName,
                "email" to email,
                "photoURL" to resolvedPhotoUrl,
                "status" to "online",
                "lastSeen" to now,
                "uid" to FieldValue.delete(),
                "displayNameLower" to FieldValue.delete(),
                "emailLower" to FieldValue.delete(),
                "keyVault" to FieldValue.delete(),
                "keyVaults" to FieldValue.delete(),
                "recoveryKeyBackup" to FieldValue.delete()
            )

            var effectivePub = remotePub
            var backupPayloadToStore: String? = null
            var backupHistoryToStore: Map<String, String>? = null
            var keysUpdatedLocally = false

            if (KeyManager.hasRotatedV2Identity(user.uid)) {
                val localIdentity = KeyManager.getLocalIdentityKeyPair(user.uid)
                val localPub = localIdentity?.let { E2eeCrypto.encodePublicKey(it.public) } ?: ""
                val localRecoveryCode = KeyManager.getOrCreateLocalRecoveryCode(user.uid)
                if (localIdentity != null && localPub.isNotBlank() && !localRecoveryCode.isNullOrBlank()) {
                    if (remotePub != localPub ||
                        !privateBackup.startsWith(E2eeCrypto.VAULT_V2_PREFIX) ||
                        !privateBackupsMap.containsKey(localPub)
                    ) {
                        userMap["publicKey"] = localPub
                        backupPayloadToStore = E2eeCrypto.wrapKeyPairWithRecoveryCode(localIdentity, user.uid, localRecoveryCode)
                        backupHistoryToStore = KeyManager.wrapAllLocalKeysWithRecoveryCode(user.uid, localRecoveryCode)
                    }
                    effectivePub = localPub
                }
            } else if (KeyManager.hasLegacyLocalIdentity(user.uid) || existingV2Backup.isBlank()) {
                val rotated = KeyManager.rotateIdentityKeyPair(user.uid)
                if (rotated != null) {
                    val wrapped = E2eeCrypto.wrapKeyPairWithRecoveryCode(rotated.keyPair, user.uid, rotated.recoveryCode)
                    userMap["publicKey"] = rotated.publicKeyB64
                    backupPayloadToStore = wrapped
                    backupHistoryToStore = KeyManager.wrapAllLocalKeysWithRecoveryCode(user.uid, rotated.recoveryCode)
                    effectivePub = rotated.publicKeyB64
                    keysUpdatedLocally = true
                }
            } else {
                if (!privateBackup.startsWith(E2eeCrypto.VAULT_V2_PREFIX) && existingV2Backup.isNotBlank()) {
                    backupPayloadToStore = existingV2Backup
                }
                KeyManager.setNeedsRecoveryRestore(user.uid, true)
            }

            if (backupPayloadToStore != null && effectivePub.isNotBlank()) {
                val dataToWrite = mutableMapOf<String, Any>(
                    "publicKey" to effectivePub,
                    "recoveryKeyBackup" to backupPayloadToStore,
                    "updatedAt" to now
                )
                if (!backupHistoryToStore.isNullOrEmpty()) {
                    dataToWrite["backups"] = backupHistoryToStore
                }
                runCatching {
                    backupRef.set(dataToWrite, SetOptions.merge()).await()
                    backupSyncErrorFlow.value = null
                }.onFailure { e ->
                    if ((e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                        backupSyncErrorFlow.value = "permission_denied"
                    }
                    Log.w("ChatRepository", "Unable to sync private key backup; ensure latest firestore.rules are deployed", e)
                }
            } else if (backupPermissionDenied) {
                backupSyncErrorFlow.value = "permission_denied"
            } else {
                backupSyncErrorFlow.value = null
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
                email = email,
                photoURL = resolvedPhotoUrl,
                publicKey = effectivePub.ifBlank { cached?.publicKey ?: "" },
                status = "online",
                showOnlineStatus = cached?.showOnlineStatus ?: (snapshot.getBoolean("showOnlineStatus") ?: true),
                lastSeen = now
            )
            if (keysUpdatedLocally) {
                notifyKeysChanged()
            }
        }.onFailure { e ->
            Log.e("ChatRepository", "Error ensuring user document", e)
        }
    }

    private fun parseBackupsMap(raw: Any?): Map<String, String> =
        (raw as? Map<*, *>)?.entries
            ?.mapNotNull { (k, v) ->
                val pub = k as? String
                val payload = v as? String
                if (!pub.isNullOrBlank() && !payload.isNullOrBlank()) pub to payload else null
            }?.toMap().orEmpty()

    suspend fun getLocalRecoveryCode(): String? {
        val uid = auth.currentUser?.uid ?: return null
        return KeyManager.getLocalRecoveryCode(uid)
    }

    fun needsKeyRecoveryRestore(): Boolean {
        val uid = auth.currentUser?.uid ?: return false
        return KeyManager.needsRecoveryRestore(uid)
    }

    suspend fun rotateIdentityKeys(): Result<String> = withContext(Dispatchers.IO + NonCancellable) {
        val user = auth.currentUser ?: return@withContext Result.failure(IllegalStateException("Not signed in"))
        runCatching {
            val rotated = KeyManager.rotateIdentityKeyPair(user.uid)
                ?: throw IllegalStateException("Key rotation unavailable")
            val wrapped = E2eeCrypto.wrapKeyPairWithRecoveryCode(rotated.keyPair, user.uid, rotated.recoveryCode)
            val allBackups = KeyManager.wrapAllLocalKeysWithRecoveryCode(user.uid, rotated.recoveryCode)
            val now = Timestamp.now()
            runCatching {
                privateKeyBackupRef(user.uid).set(
                    mapOf(
                        "publicKey" to rotated.publicKeyB64,
                        "recoveryKeyBackup" to wrapped,
                        "backups" to allBackups,
                        "updatedAt" to now
                    ),
                    SetOptions.merge()
                ).await()
                backupSyncErrorFlow.value = null
            }.onFailure { e ->
                if ((e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                    backupSyncErrorFlow.value = "permission_denied"
                    throw BackupPermissionDeniedException()
                }
                throw e
            }
            db.collection("users").document(user.uid).set(
                mapOf(
                    "publicKey" to rotated.publicKeyB64,
                    "recoveryKeyBackup" to FieldValue.delete(),
                    "keyVault" to FieldValue.delete(),
                    "keyVaults" to FieldValue.delete()
                ),
                SetOptions.merge()
            ).await()
            profileCache[user.uid] = (profileCache[user.uid] ?: UserProfile(uid = user.uid)).copy(
                publicKey = rotated.publicKeyB64
            )
            notifyKeysChanged()
            rotated.recoveryCode
        }
    }

    suspend fun restoreIdentityWithRecoveryCode(recoveryCode: String): Result<Unit> = withContext(Dispatchers.IO + NonCancellable) {
        val user = auth.currentUser ?: return@withContext Result.failure(IllegalStateException("Not signed in"))
        runCatching {
            val doc = db.collection("users").document(user.uid).get().await()
            val profile = doc.toUserProfileSafe()
                ?: throw IllegalStateException("User profile not found")
            val backupSnap = try {
                privateKeyBackupRef(user.uid).get().await()
            } catch (e: Exception) {
                if ((e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                    backupSyncErrorFlow.value = "permission_denied"
                    throw BackupPermissionDeniedException()
                }
                throw e
            }
            backupSyncErrorFlow.value = null
            val privateBackup = backupSnap.getString("recoveryKeyBackup") ?: ""
            val privateBackupsMap = parseBackupsMap(backupSnap.get("backups"))
            val legacyTopLevelBackup = doc.getString("recoveryKeyBackup") ?: ""
            val effectiveBackup = privateBackup.takeIf { it.startsWith(E2eeCrypto.VAULT_V2_PREFIX) }
                ?: legacyTopLevelBackup.takeIf { it.startsWith(E2eeCrypto.VAULT_V2_PREFIX) }
                ?: privateBackupsMap.values.firstOrNull { it.startsWith(E2eeCrypto.VAULT_V2_PREFIX) }
                ?: throw NoRecoveryBackupFoundException()
            val effectivePub = profile.publicKey.ifBlank { backupSnap.getString("publicKey") ?: "" }
            val restored = KeyManager.restoreIdentityFromRecoveryCode(
                uid = user.uid,
                remotePublicKeyB64 = effectivePub,
                remoteVaultPayload = effectiveBackup,
                recoveryCode = recoveryCode,
                remoteBackups = privateBackupsMap
            )
            if (!restored) {
                throw InvalidRecoveryCodeException()
            }
            val restoredPub = KeyManager.getCachedPublicKeyBase64(user.uid) ?: effectivePub
            if (restoredPub.isNotBlank() && profile.publicKey != restoredPub) {
                runCatching {
                    db.collection("users").document(user.uid).update("publicKey", restoredPub).await()
                }
            }
            if (!privateBackup.startsWith(E2eeCrypto.VAULT_V2_PREFIX) && legacyTopLevelBackup.startsWith(E2eeCrypto.VAULT_V2_PREFIX)) {
                runCatching {
                    privateKeyBackupRef(user.uid).set(
                        mapOf(
                            "publicKey" to restoredPub,
                            "recoveryKeyBackup" to legacyTopLevelBackup,
                            "updatedAt" to Timestamp.now()
                        ),
                        SetOptions.merge()
                    ).await()
                    db.collection("users").document(user.uid).update("recoveryKeyBackup", FieldValue.delete()).await()
                }
            }
            profileCache[user.uid] = profile.copy(publicKey = restoredPub)
            notifyKeysChanged()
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
        profileCache[userId]?.let { cached ->
            profileCache[userId] = cached.copy(showOnlineStatus = show)
        }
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
        if (userId.isBlank() || auth.currentUser == null) {
            trySend(null)
            close()
            return@callbackFlow
        }
        profileCache[userId]?.let { trySend(it) }
        val listener = db.collection("users").document(userId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener
                val profile = snapshot?.toUserProfileSafe()
                if (profile != null) {
                    profileCache[userId] = profile
                }
                trySend(profile)
            }
        awaitClose { listener.remove() }
    }.buffer(Channel.UNLIMITED)

    fun getTypingStatus(chatId: String, userId: String): Flow<Boolean> = callbackFlow {
        if (chatId.isBlank() || chatId == NEW_CHAT_ID || userId.isBlank()) {
            trySend(false)
            awaitClose { }
            return@callbackFlow
        }
        val listener = db.collection("chats").document(chatId).collection("typing").document(userId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener
                val status = snapshot?.let { doc ->
                    runCatching { doc.toObject(TypingStatus::class.java) }.getOrNull()
                }
                trySend(status?.isTyping ?: false)
            }
        awaitClose { listener.remove() }
    }.buffer(Channel.UNLIMITED)

    suspend fun toggleMessageReaction(
        chatId: String,
        messageId: String,
        reactionKey: String,
        otherUserIdHint: String = "",
        currentDecryptedReactionKey: String? = null,
        senderIdHint: String = "",
        senderPublicKeyHint: String = "",
        recipientPublicKeyHint: String = ""
    ) = withContext(Dispatchers.IO + NonCancellable) {
        if (chatId.isBlank() || chatId == NEW_CHAT_ID || messageId.isBlank()) return@withContext
        val userId = auth.currentUser?.uid ?: return@withContext
        if (MessageReaction.fromKey(reactionKey) == null) return@withContext

        val effectiveOtherId = otherUserIdHint.ifBlank {
            chatsCache[userId]?.find { it.id == chatId }?.participants?.find { it != userId }
                ?: runCatching {
                    val chatDoc = db.collection("chats").document(chatId).get().await()
                    (chatDoc.get("participants") as? List<*>)
                        ?.mapNotNull { it as? String }
                        ?.find { it != userId }
                }.getOrNull()
                ?: userId
        }

        val expectedMyPub = if (senderIdHint == userId) {
            senderPublicKeyHint
        } else {
            recipientPublicKeyHint
        }
        val peerPubKey = if (senderIdHint == userId) {
            recipientPublicKeyHint.ifBlank { resolvePeerPublicKey(effectiveOtherId) }
        } else {
            senderPublicKeyHint.ifBlank { resolvePeerPublicKey(effectiveOtherId) }
        }

        val sharedKey = if (peerPubKey.isNotBlank()) {
            KeyManager.getOrDeriveConversationKey(
                myUid = userId,
                otherUid = effectiveOtherId,
                peerPublicKeyB64 = peerPubKey,
                expectedMyPublicKeyB64 = expectedMyPub
            )
        } else {
            null
        }

        val msgRef = db.collection("chats").document(chatId)
            .collection("messages").document(messageId)
        val rxAad = E2eeCrypto.buildReactionAad(chatId, messageId, userId)

        val alreadySameReaction = if (currentDecryptedReactionKey != null) {
            currentDecryptedReactionKey == reactionKey
        } else {
            val rawExisting = runCatching {
                val snap = msgRef.get().await()
                val map = snap.get("reactions") as? Map<*, *>
                map?.get(userId) as? String
            }.getOrNull()
            val decodedExisting = when {
                rawExisting.isNullOrBlank() -> null
                E2eeCrypto.isCiphertext(rawExisting) -> sharedKey?.let {
                    E2eeCrypto.decrypt(rawExisting, it, rxAad)
                }
                else -> rawExisting
            }
            decodedExisting == reactionKey
        }

        val nextValue: Any = if (alreadySameReaction) {
            FieldValue.delete()
        } else if (sharedKey != null) {
            val encryptedReaction = E2eeCrypto.encrypt(reactionKey, sharedKey, rxAad)
            decryptedReactionCache["$userId|rx|$messageId|$userId|${encryptedReaction.hashCode()}"] = reactionKey
            encryptedReaction
        } else {
            reactionKey
        }

        runCatching {
            msgRef.update("reactions.$userId", nextValue).await()
        }.onFailure { e ->
            Log.e("ChatRepository", "Error updating message reaction", e)
        }
    }

    suspend fun setTypingStatus(chatId: String, isTyping: Boolean) {
        if (chatId.isBlank() || chatId == NEW_CHAT_ID) return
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

    fun observeCalls(): Flow<List<CallRecord>> = callbackFlow {
        val userId = auth.currentUser?.uid ?: run {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val listener = db.collection("calls")
            .whereArrayContains("participants", userId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e("ChatRepository", "Error observing calls", error)
                    close(error)
                    return@addSnapshotListener
                }
                val calls = snapshot?.documents
                    ?.mapNotNull { doc ->
                        val data = doc.data ?: return@mapNotNull null
                        parseCallRecordFromFields(doc.id, data)
                    }
                    ?.sortedByDescending {
                        it.timestamp.seconds * 1_000_000_000L + it.timestamp.nanoseconds
                    }
                    .orEmpty()
                trySend(calls)
            }
        awaitClose { listener.remove() }
    }.buffer(Channel.UNLIMITED)

    suspend fun createOutgoingCall(
        otherUserId: String,
        isVideoCall: Boolean,
        offerSdp: String
    ): Result<String> = withContext(Dispatchers.IO + NonCancellable) {
        val userId = auth.currentUser?.uid
            ?: return@withContext Result.failure(IllegalStateException("Not authenticated"))
        if (otherUserId.isBlank() || otherUserId == userId) {
            return@withContext Result.failure(IllegalArgumentException("Invalid recipient"))
        }
        runCatching {
            val callRef = db.collection("calls").document()
            callRef.set(
                mapOf(
                    "id" to callRef.id,
                    "participants" to listOf(userId, otherUserId),
                    "callerId" to userId,
                    "calleeId" to otherUserId,
                    "type" to if (isVideoCall) "video" else "voice",
                    "status" to "ringing",
                    "offer" to mapOf(
                        "type" to "offer",
                        "sdp" to offerSdp
                    ),
                    "timestamp" to Timestamp.now()
                )
            ).await()
            callRef.id
        }
    }

    suspend fun updateCallOffer(callId: String, offerSdp: String) = withContext(Dispatchers.IO + NonCancellable) {
        if (callId.isBlank() || offerSdp.isBlank()) return@withContext
        runCatching {
            db.collection("calls").document(callId).update(
                "offer",
                mapOf(
                    "type" to "offer",
                    "sdp" to offerSdp
                )
            ).await()
        }.onFailure { e ->
            Log.e("ChatRepository", "Error updating restarted call offer", e)
        }
    }

    suspend fun updateCallAnswer(callId: String, answerSdp: String) = withContext(Dispatchers.IO + NonCancellable) {
        if (callId.isBlank()) return@withContext
        runCatching {
            db.collection("calls").document(callId).update(
                mapOf(
                    "answer" to mapOf(
                        "type" to "answer",
                        "sdp" to answerSdp
                    ),
                    "status" to "answered"
                )
            ).await()
        }.onFailure { e ->
            Log.e("ChatRepository", "Error updating call answer", e)
        }
    }

    suspend fun updateCallStatus(
        callId: String,
        status: String,
        durationSeconds: Long? = null
    ) = withContext(Dispatchers.IO + NonCancellable) {
        if (callId.isBlank()) return@withContext
        runCatching {
            val updates = if (durationSeconds != null && durationSeconds > 0L) {
                mapOf("status" to status, "durationSeconds" to durationSeconds)
            } else {
                mapOf("status" to status)
            }
            db.collection("calls").document(callId).update(updates).await()
        }.onFailure { e ->
            Log.w("ChatRepository", "Error updating call status to $status", e)
        }
    }

    suspend fun addIceCandidate(
        callId: String,
        isCaller: Boolean,
        sdp: String,
        sdpMid: String,
        sdpMLineIndex: Int
    ) = withContext(Dispatchers.IO + NonCancellable) {
        if (callId.isBlank() || sdp.isBlank()) return@withContext
        val subcollection = if (isCaller) "callerCandidates" else "calleeCandidates"
        runCatching {
            db.collection("calls").document(callId)
                .collection(subcollection)
                .add(
                    mapOf(
                        "sdp" to sdp,
                        "sdpMid" to sdpMid,
                        "sdpMLineIndex" to sdpMLineIndex
                    )
                ).await()
        }.onFailure { e ->
            Log.w("ChatRepository", "Error adding ICE candidate", e)
        }
    }

    fun observeCall(callId: String): Flow<CallRecord?> = callbackFlow {
        if (callId.isBlank()) {
            trySend(null)
            close()
            return@callbackFlow
        }
        val listener = db.collection("calls").document(callId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val data = snapshot?.data
                val parsed = if (data != null) parseCallRecordFromFields(snapshot.id, data) else null
                trySend(parsed)
            }
        awaitClose { listener.remove() }
    }.buffer(Channel.UNLIMITED)

    fun observeIncomingCalls(): Flow<List<CallRecord>> = callbackFlow {
        val userId = auth.currentUser?.uid ?: run {
            trySend(emptyList())
            close()
            return@callbackFlow
        }
        val listener = db.collection("calls")
            .whereArrayContains("participants", userId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w("ChatRepository", "Error observing incoming calls", error)
                    return@addSnapshotListener
                }
                val calls = snapshot?.documents
                    ?.mapNotNull { doc ->
                        val data = doc.data ?: return@mapNotNull null
                        parseCallRecordFromFields(doc.id, data)
                    }
                    ?.filter { it.calleeId == userId && it.status == "ringing" && it.offerSdp.isNotBlank() }
                    ?.sortedByDescending {
                        it.timestamp.seconds * 1_000_000_000L + it.timestamp.nanoseconds
                    }
                    .orEmpty()
                trySend(calls)
            }
        awaitClose { listener.remove() }
    }.buffer(Channel.UNLIMITED)

    fun observeIceCandidates(callId: String, fromCaller: Boolean): Flow<IceCandidateSignal> = callbackFlow {
        if (callId.isBlank()) {
            close()
            return@callbackFlow
        }
        val subcollection = if (fromCaller) "callerCandidates" else "calleeCandidates"
        val listener = db.collection("calls").document(callId)
            .collection(subcollection)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w("ChatRepository", "Error observing ICE candidates", error)
                    return@addSnapshotListener
                }
                snapshot?.documentChanges
                    ?.filter { it.type == DocumentChange.Type.ADDED }
                    ?.forEach { change ->
                        val doc = change.document
                        val sdp = doc.getString("sdp").orEmpty()
                        val sdpMid = doc.getString("sdpMid").orEmpty()
                        val mLineIndex = (doc.getLong("sdpMLineIndex") ?: 0L).toInt()
                        if (sdp.isNotBlank()) {
                            trySend(IceCandidateSignal(sdp = sdp, sdpMid = sdpMid, sdpMLineIndex = mLineIndex))
                        }
                    }
            }
        awaitClose { listener.remove() }
    }.buffer(Channel.UNLIMITED)

    suspend fun registerFcmToken(token: String) = withContext(Dispatchers.IO + NonCancellable) {
        val userId = auth.currentUser?.uid ?: return@withContext
        val cleaned = token.trim()
        if (cleaned.isBlank()) return@withContext
        runCatching {
            db.collection("users").document(userId)
                .collection("private").document("fcm")
                .set(
                    mapOf(
                        "token" to cleaned,
                        "platform" to "android",
                        "updatedAt" to Timestamp.now()
                    ),
                    SetOptions.merge()
                ).await()
        }.onFailure { e ->
            Log.w("ChatRepository", "Unable to register private FCM token", e)
        }
    }

    suspend fun unregisterFcmToken() = withContext(Dispatchers.IO + NonCancellable) {
        val userId = auth.currentUser?.uid ?: return@withContext
        runCatching {
            db.collection("users").document(userId)
                .collection("private").document("fcm")
                .delete()
                .await()
        }.onFailure { e ->
            Log.w("ChatRepository", "Unable to clear private FCM token", e)
        }
    }
}
