package com.securechat.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.google.firebase.Timestamp
import com.securechat.app.R
import com.securechat.app.data.model.UserProfile
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

fun canSeePeerPresence(viewerShowOnline: Boolean, peerProfile: UserProfile?): Boolean =
    viewerShowOnline && peerProfile != null && peerProfile.showOnlineStatus

fun isPeerOnlineForViewer(viewerShowOnline: Boolean, peerProfile: UserProfile?): Boolean =
    canSeePeerPresence(viewerShowOnline, peerProfile) && peerProfile?.status == "online"

@Composable
fun formatLastSeenText(lastSeen: Timestamp): String {
    val locale = Locale.getDefault()
    val date = lastSeen.toDate()
    val nowMs = System.currentTimeMillis()
    val diff = (nowMs - date.time).coerceAtLeast(0L)

    val msgCal = Calendar.getInstance().apply { time = date }
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
    val yesterdayCal = Calendar.getInstance().apply {
        timeInMillis = nowMs
        add(Calendar.DAY_OF_YEAR, -1)
    }

    val sameDay = msgCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
        msgCal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR)
    val isYesterday = msgCal.get(Calendar.YEAR) == yesterdayCal.get(Calendar.YEAR) &&
        msgCal.get(Calendar.DAY_OF_YEAR) == yesterdayCal.get(Calendar.DAY_OF_YEAR)
    val sameYear = msgCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR)

    return when {
        diff < 60_000L -> stringResource(R.string.last_seen_just_now)
        diff < 3_600_000L -> stringResource(R.string.last_seen_minutes, (diff / 60_000L).toInt().coerceAtLeast(1))
        sameDay -> stringResource(R.string.last_seen_hours, (diff / 3_600_000L).toInt().coerceAtLeast(1))
        isYesterday -> stringResource(R.string.last_seen_yesterday)
        sameYear -> {
            val formatted = remember(date.time, locale) {
                SimpleDateFormat("MMM d", locale).format(date)
            }
            stringResource(R.string.last_seen_date, formatted)
        }
        else -> {
            val formatted = remember(date.time, locale) {
                SimpleDateFormat("MMM d, yyyy", locale).format(date)
            }
            stringResource(R.string.last_seen_date, formatted)
        }
    }
}
