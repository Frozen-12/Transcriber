package com.frozen12.transcriber

import com.frozen12.transcriber.engine.summaryTextFromTranscript
import org.junit.Assert.assertEquals
import org.junit.Test

class SummaryOnlyJvmTest {
    @Test fun structuredTranscriptLosesTimestampsButKeepsSpeakers() {
        val raw = "[0:00 – 0:01] Я: Привет.\n[0:02 – 0:03] Собеседник: Да.\n[1:02:03 – 1:02:05] Участник 2: Пока."
        assertEquals(
            "Я: Привет.\nСобеседник: Да.\nУчастник 2: Пока.",
            summaryTextFromTranscript(raw),
        )
    }

    @Test fun plainTranscriptIsReadyForSummaryAndEmptyIsRejected() {
        val plain = "Участник 1: Привет.\nУчастник 2: Да."
        assertEquals(plain, summaryTextFromTranscript(plain))
        assertEquals("", summaryTextFromTranscript("   \n"))
        assertEquals("", summaryTextFromTranscript(null))
    }
}
