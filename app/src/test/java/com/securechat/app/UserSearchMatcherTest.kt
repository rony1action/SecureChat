package com.securechat.app

import com.securechat.app.data.model.UserProfile
import com.securechat.app.data.repository.ChatRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserSearchMatcherTest {

    private val sampleUsers = listOf(
        UserProfile(
            uid = "uid_alex_1234567890",
            displayName = "Alex Morgan",
            displayNameLower = "alex morgan",
            email = "alex.morgan@example.com",
            emailLower = "alex.morgan@example.com",
            status = "online",
            showOnlineStatus = true
        ),
        UserProfile(
            uid = "uid_rony_9876543210",
            displayName = "Md Rony",
            displayNameLower = "",
            email = "rony1duet@gmail.com",
            emailLower = "",
            status = "offline",
            showOnlineStatus = true
        ),
        UserProfile(
            uid = "uid_samira_555",
            displayName = "Samira Rahman",
            displayNameLower = "samira rahman",
            email = "samira.r@company.io",
            emailLower = "samira.r@company.io",
            status = "online",
            showOnlineStatus = true
        )
    )

    @Test
    fun matchesMissingLowercaseFieldsAndPartialEmailSubstring() {
        val results = ChatRepository.rankAndFilterUsers(sampleUsers, "duet")
        assertEquals(listOf("uid_rony_9876543210"), results.map { it.uid })
    }

    @Test
    fun matchesMultiWordOutOfOrderTokens() {
        val results = ChatRepository.rankAndFilterUsers(sampleUsers, "morgan alex")
        assertEquals(listOf("uid_alex_1234567890"), results.map { it.uid })
    }

    @Test
    fun matchesCompactQueryIgnoringSpaces() {
        val results = ChatRepository.rankAndFilterUsers(sampleUsers, "alexmorgan")
        assertEquals(listOf("uid_alex_1234567890"), results.map { it.uid })
    }

    @Test
    fun matchesFuzzySingleCharTypo() {
        val results = ChatRepository.rankAndFilterUsers(sampleUsers, "samria")
        assertEquals(listOf("uid_samira_555"), results.map { it.uid })
    }

    @Test
    fun ranksExactPrefixHigherThanSubstring() {
        val results = ChatRepository.rankAndFilterUsers(sampleUsers, "alex")
        assertTrue(results.isNotEmpty())
        assertEquals("uid_alex_1234567890", results.first().uid)
    }

    @Test
    fun matchesSingleCharacterPrefix() {
        val results = ChatRepository.rankAndFilterUsers(sampleUsers, "s")
        assertEquals(listOf("uid_samira_555"), results.map { it.uid })
    }
}
