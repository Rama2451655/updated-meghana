package com.riya.assistant

import com.riya.assistant.ai.AiEngineRouter
import com.riya.assistant.ai.CommandIntent
import com.riya.assistant.ai.WakeMatchResult
import com.riya.assistant.core.model.RiyaSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandParserTest {
    private val router = AiEngineRouter()
    private val settings = RiyaSettings(assistantName = "Meghna")

    @Test
    fun matchesNexaWakePhrases() {
        assertTrue(router.matchWakePhrase("Meghna", settings) is WakeMatchResult.WakeOnly)
        assertTrue(router.matchWakePhrase("Hey Meghna", settings) is WakeMatchResult.WakeOnly)
        assertTrue(router.matchWakePhrase("Ok Meghna", settings) is WakeMatchResult.WakeOnly)

        val withCmd = router.matchWakePhrase("Hey Meghna, open YouTube", settings) as WakeMatchResult.WakeWithCommand
        assertEquals("open YouTube", withCmd.command)
    }

    @Test
    fun parsesAllCoreIntents() {
        assertTrue(router.parseIntent("lock them", settings) is CommandIntent.LockPhone)
        assertTrue(router.parseIntent("open lock", settings) is CommandIntent.UnlockPhone)
        assertTrue(router.parseIntent("answer call", settings) is CommandIntent.AnswerIncomingCall)
        assertTrue(router.parseIntent("reject call", settings) is CommandIntent.RejectIncomingCall)
        assertTrue(router.parseIntent("start typing", settings) is CommandIntent.DictateText)
        assertTrue(router.parseIntent("send", settings) is CommandIntent.SendActiveMessage)
        assertTrue(router.parseIntent("next", settings) is CommandIntent.MediaAction)
        assertTrue(router.parseIntent("go home", settings) is CommandIntent.NavigateHome)
        assertTrue(router.parseIntent("go back", settings) is CommandIntent.NavigateBack)

        val openApp = router.parseIntent("open Spotify", settings) as CommandIntent.OpenApp
        assertEquals("Spotify", openApp.appName)

        val pay = router.parseIntent("pay 250 to Ravi on PhonePe", settings) as CommandIntent.UpiPayment
        assertEquals("250", pay.amount)
        assertEquals("Ravi", pay.recipient)
        assertEquals("PhonePe", pay.appName)
    }

    @Test
    fun parsesUnlockAndWhatsApp() {
        assertTrue(router.parseIntent("unlock phone", settings) is CommandIntent.UnlockPhone)
        val wa = router.parseIntent("open whatsapp vinod", settings) as CommandIntent.WhatsAppAction
        assertEquals("vinod", wa.contactOrPhone)
        val msg = router.parseIntent("whatsapp vinod saying hello", settings) as CommandIntent.WhatsAppAction
        assertEquals("vinod", msg.contactOrPhone)
        assertEquals("hello", msg.message)
        assertTrue(router.parseIntent("open whatsapp", settings) is CommandIntent.OpenApp)
    }

    private fun media(text: String) = router.parseIntent(text, settings) as CommandIntent.MediaAction

    @Test
    fun parsesNextPreviousVariants() {
        for (t in listOf("next", "Next.", "next song", "next song please", "play next", "play the next song",
            "go to next song", "skip", "skip this song", "Meghna, next track", "hey riya next video")) {
            assertEquals(t, "next", media(t).command)
        }
        for (t in listOf("previous", "prev", "previous song", "go to previous song", "play previous", "previous video")) {
            assertEquals(t, "previous", media(t).command)
        }
    }

    @Test
    fun mediaTargetsAreRoutedCorrectly() {
        assertEquals("media", media("next song").target)
        assertEquals("reel", media("next reel").target)
        assertEquals("reel", media("previous short").target)
        assertEquals("any", media("next video").target)
        assertEquals("any", media("next").target)
    }

    @Test
    fun parsesPlayPause() {
        assertEquals("play", media("play").command)
        assertEquals("play", media("resume music").command)
        assertEquals("pause", media("pause").command)
        assertEquals("pause", media("pause the video").command)
        assertEquals("pause", media("stop music").command)
        assertEquals("toggle", media("toggle").command)
    }

    @Test
    fun mediaParserDoesNotHijackOtherCommands() {
        assertTrue(router.parseIntent("go back", settings) is CommandIntent.NavigateBack)
        assertTrue(router.parseIntent("open Spotify", settings) is CommandIntent.OpenApp)
        assertTrue(router.parseIntent("stop", settings) !is CommandIntent.MediaAction)
        assertTrue(router.parseIntent("what is the next planet", settings) !is CommandIntent.MediaAction)
    }

    private fun search(t: String) = router.parseIntent(t, settings) as CommandIntent.SearchInApp

    @Test
    fun parsesGoBackAndGoHomeVariants() {
        for (t in listOf("go back", "Go back.", "back", "press back", "navigate back")) {
            assertTrue(t, router.parseIntent(t, settings) is CommandIntent.NavigateBack)
        }
        for (t in listOf("go home", "Go home.", "home", "home screen", "go to home screen", "press home", "take me home")) {
            assertTrue(t, router.parseIntent(t, settings) is CommandIntent.NavigateHome)
        }
    }

    @Test
    fun parsesOpenAppVariants() {
        for (t in listOf("open chrome", "launch chrome", "open the chrome app", "Open Chrome.")) {
            val i = router.parseIntent(t, settings) as CommandIntent.OpenApp
            assertEquals(t, "chrome", i.appName.lowercase())
        }
    }

    @Test
    fun parsesSearchInAnyApp() {
        search("search cats").also { assertEquals("cats", it.query); assertEquals(null, it.appName) }
        search("search for best phones").also { assertEquals("best phones", it.query); assertEquals(null, it.appName) }
        search("search arijit songs on youtube").also { assertEquals("arijit songs", it.query); assertEquals("youtube", it.appName) }
        search("search youtube for arijit songs").also { assertEquals("arijit songs", it.query); assertEquals("youtube", it.appName) }
        search("open chrome and search for weather today").also { assertEquals("weather today", it.query); assertEquals("chrome", it.appName) }
        search("open spotify then search kesariya").also { assertEquals("kesariya", it.query); assertEquals("spotify", it.appName) }
        search("youtube search cooking videos").also { assertEquals("cooking videos", it.query); assertEquals("youtube", it.appName) }
        search("search cats on the web").also { assertEquals("web", it.appName) }
    }

    @Test
    fun searchDoesNotHijackWhatsAppOrOpen() {
        assertTrue(router.parseIntent("open whatsapp", settings) is CommandIntent.OpenApp)
        assertTrue(router.parseIntent("google chrome", settings) !is CommandIntent.SearchInApp)
    }

    @Test
    fun switchesLanguageByVoice() {
        for (t in listOf("let's continue in english", "continue in english", "speak english", "switch to english",
            "english lo matladu", "ఇంగ్లీష్ లో మాట్లాడు", "change language to english")) {
            val i = router.parseIntent(t, settings) as CommandIntent.SwitchLanguage
            assertEquals(t, "en-IN", i.languageTag)
        }
        for (t in listOf("continue in telugu", "telugu lo matladu", "తెలుగులో మాట్లాడు", "switch to telugu")) {
            val i = router.parseIntent(t, settings) as CommandIntent.SwitchLanguage
            assertEquals(t, "te-IN", i.languageTag)
        }
    }

    @Test
    fun languageSwitchDoesNotHijackOtherCommands() {
        assertTrue(router.parseIntent("search english songs", settings) !is CommandIntent.SwitchLanguage)
        assertTrue(router.parseIntent("play english songs", settings) !is CommandIntent.SwitchLanguage)
        assertTrue(router.parseIntent("translate hello to english", settings) !is CommandIntent.SwitchLanguage)
    }

    @Test
    fun teluguScriptCommandsAreUnderstood() {
        assertTrue(router.parseIntent("ఓపెన్ క్రోమ్", settings) is CommandIntent.OpenApp)
        assertTrue(router.parseIntent("నెక్స్ట్", settings) is CommandIntent.MediaAction)
        assertTrue(router.parseIntent("బ్యాక్", settings) is CommandIntent.NavigateBack)
    }

    @Test
    fun defaultLanguageIsTeluguAndGreetingMatches() {
        assertEquals("te-IN", com.riya.assistant.core.model.RiyaSettings().languageTag)
        assertEquals("Hmm, vintunna cheppu rama", com.riya.assistant.ai.NexaLanguage.greeting("te-IN"))
    }
}
