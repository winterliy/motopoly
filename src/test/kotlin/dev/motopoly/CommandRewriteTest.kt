package dev.motopoly

import dev.motopoly.command.CommandRewrite
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CommandRewriteTest {
    @Test
    fun takesOverOnlyG() {
        assertEquals("/motopoly:/g", CommandRewrite.rewrite("//g"))
        assertEquals("/motopoly:/g 70", CommandRewrite.rewrite("//G   70 "))
        assertNull(CommandRewrite.rewrite("//gen sphere"))
        assertNull(CommandRewrite.rewrite("//generate x"))
        assertNull(CommandRewrite.rewrite("/g hi"))
    }
}
