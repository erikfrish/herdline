package io.github.erikfrish.herdline.core

import io.github.erikfrish.herdline.data.Node
import io.github.erikfrish.herdline.ui.nodes.HostReason
import io.github.erikfrish.herdline.ui.nodes.hostReason
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test

class SecondFactorTest {
    private class Link : FakeNativeLink() {
        val events = LinkedBlockingQueue<String>()
        override fun nextEvent(session: Long, timeoutMs: Int): String? = events.poll(20, TimeUnit.MILLISECONDS)
    }

    @Test
    fun aHostAskingForAVerificationCodeIsASecondFactorNeverARejectedPassword() {
        val link = Link()
        val c = Connection(Node(name = "n", address = "h", user = "u"), link)
        c.start("{}")
        link.events.add("""{"type":"second_factor","hop":1,"host":"box:22"}""")
        val deadline = System.currentTimeMillis() + 5_000
        while (c.state.value !is Connection.State.SecondFactor && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals(Connection.State.SecondFactor(1, "box:22"), c.state.value)
        assertEquals(HostReason.SecondFactor, hostReason(c.state.value))
        c.close()
    }

    @Test
    fun aHostPromptShowsItsQuestionsAndAnAnswerGoesBackAsJson() {
        val link = object : FakeNativeLink() {
            val events = LinkedBlockingQueue<String>()
            var answered: String? = "unset"
            override fun nextEvent(session: Long, timeoutMs: Int): String? = events.poll(20, TimeUnit.MILLISECONDS)
            override fun answerAuthPrompt(session: Long, answersJson: String?) { answered = answersJson }
        }
        val c = Connection(Node(name = "n", address = "h", user = "u"), link)
        c.start("{}")
        link.events.add(
            """{"type":"auth_prompt","hop":0,"host":"box:22","name":"","instructions":"Duo",
                "prompts":[{"prompt":"Code: ","echo":false},{"prompt":"Name: ","echo":true}]}""",
        )
        val deadline = System.currentTimeMillis() + 5_000
        while (c.state.value !is Connection.State.AuthPrompt && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals(
            Connection.State.AuthPrompt(
                0, "box:22", "", "Duo",
                listOf(Connection.Prompt("Code: ", false), Connection.Prompt("Name: ", true)),
            ),
            c.state.value,
        )
        c.answerAuthPrompt(listOf("123456", "me"))
        assertEquals("""["123456","me"]""", link.answered)
        assertEquals(Connection.State.Connecting, c.state.value)
        c.close()
    }
}
