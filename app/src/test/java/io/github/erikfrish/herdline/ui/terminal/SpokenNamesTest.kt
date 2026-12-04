package io.github.erikfrish.herdline.ui.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

/** TalkBack names: a localized one for each key whose cap reads as no word, the printed label for the rest. */
class SpokenNamesTest {

    @Test
    fun everyKeyWhoseCapIsNoWordHasItsOwnNameAndTheRestReadTheirLabel() {
        // Glyph-only caps (arrows, ↵, ⌫, ⇧, ⌨) and the icon-only image key; punctuation reads as typed.
        val unspoken = AllExtraKeys.values
            .filter { (it !is ExtraKey.Text && it.label.none(Char::isLetterOrDigit)) || it is ExtraKey.Attach }
            .map { it.label }
        // Exactly those, each with a resource of its own: a key added later needs a name, and no two read alike.
        assertEquals(unspoken.toSet(), SpokenNames.keys)
        assertEquals(unspoken.size, SpokenNames.values.toSet().size)
    }
}
