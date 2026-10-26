package io.github.voicegate.paper;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CodePromptTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private static CodePrompt.Client client(boolean bedrock, int protocol) {
        return new CodePrompt.Client() {
            @Override public boolean bedrock(UUID player) {
                return bedrock;
            }

            @Override public int protocol(UUID player) {
                return protocol;
            }
        };
    }

    @Test void bedrockPlayerGetsFormEvenWithANewProtocol() {
        assertEquals(CodePrompt.Kind.FORM, CodePrompt.choose(client(true, 800), PLAYER));
    }

    @Test void javaFromOneTwentyOneSixGetsDialog() {
        assertEquals(CodePrompt.Kind.DIALOG, CodePrompt.choose(client(false, 771), PLAYER));
        assertEquals(CodePrompt.Kind.DIALOG, CodePrompt.choose(client(false, 774), PLAYER));
    }

    @Test void olderJavaGetsChat() {
        assertEquals(CodePrompt.Kind.CHAT, CodePrompt.choose(client(false, 770), PLAYER));
        assertEquals(CodePrompt.Kind.CHAT, CodePrompt.choose(client(false, 47), PLAYER));
    }

    @Test void unknownProtocolWithoutViaVersionGetsDialog() {
        assertEquals(CodePrompt.Kind.DIALOG, CodePrompt.choose(client(false, CodePrompt.UNKNOWN), PLAYER));
    }

    @Test void codeKeepsSixDigitsWithoutSpaces() {
        assertEquals("123456", CodePrompt.code("123456"));
        assertEquals("123456", CodePrompt.code("  123456 "));
        assertEquals("123456", CodePrompt.code("123 456"));
    }

    @Test void codeKeepsLeadingZeros() {
        assertEquals("000042", CodePrompt.code("000042"));
    }

    @Test void codeRejectsWrongLengthLettersAndOtherDigits() {
        assertNull(CodePrompt.code("12345"));
        assertNull(CodePrompt.code("1234567"));
        assertNull(CodePrompt.code("12a456"));
        assertNull(CodePrompt.code(""));
        assertNull(CodePrompt.code(null));
        // Arabic-Indic digits are digits to Character.isDigit, but not a code.
        assertNull(CodePrompt.code("١٢٣٤٥٦"));
    }
}
