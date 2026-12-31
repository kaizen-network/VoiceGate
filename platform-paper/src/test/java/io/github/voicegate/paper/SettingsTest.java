package io.github.voicegate.paper;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SettingsTest {
    private static final Settings SETTINGS = new Settings(null, "survival", "", "voice", List.of(), "https://voice.example.com",
            Map.of("en", Map.of("wrong", "Wrong code.", "limited", "Too many tries."),
                    "id", Map.of("wrong", "Kodenya salah.")));

    @Test void indonesianLocaleGetsIndonesian() {
        assertEquals("Kodenya salah.", SETTINGS.message(Locale.of("id", "ID"), "wrong"));
    }

    @Test void otherLocalesGetEnglish() {
        assertEquals("Wrong code.", SETTINGS.message(Locale.of("en", "US"), "wrong"));
        assertEquals("Wrong code.", SETTINGS.message(Locale.of("fr", "FR"), "wrong"));
    }

    @Test void keyMissingInIndonesianFallsBackToEnglish() {
        assertEquals("Too many tries.", SETTINGS.message(Locale.of("id", "ID"), "limited"));
    }

    @Test void keyMissingEverywhereShowsTheKey() {
        assertEquals("expired", SETTINGS.message(Locale.of("id", "ID"), "expired"));
    }

    @Test void anyLanguageCanBeAddedAndTheCountryWins() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString("messages:\n  en: {wrong: Wrong., limited: Wait.}\n  pt: {wrong: Errado.}\n  pt-BR: {wrong: Codigo errado.}\n");
        Settings settings = Settings.load(config);
        assertEquals("Codigo errado.", settings.message(Locale.of("pt", "BR"), "wrong"));
        assertEquals("Errado.", settings.message(Locale.of("pt", "PT"), "wrong"));
        assertEquals("Wait.", settings.message(Locale.of("pt", "BR"), "limited"));
        assertEquals("Wrong.", settings.message(Locale.of("de", "DE"), "wrong"));
    }

    @Test void missingKeyInServerConfigUsesBundledDefault() throws Exception {
        YamlConfiguration bundled = YamlConfiguration.loadConfiguration(
                new InputStreamReader(SettingsTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        // A file written by an older version: one English key, nothing at all for id.
        YamlConfiguration server = new YamlConfiguration();
        server.loadFromString("messages:\n  en:\n    wrong: \"Custom wrong.\"\n");
        server.setDefaults(bundled);
        Settings settings = Settings.load(server);

        assertEquals("Custom wrong.", settings.message(Locale.ENGLISH, "wrong"));
        assertEquals(bundled.getString("messages.en.limited"), settings.message(Locale.ENGLISH, "limited"));
        assertEquals(bundled.getString("messages.id.limited"), settings.message(Locale.of("id", "ID"), "limited"));
        assertEquals(bundled.getString("messages.id.wrong"), settings.message(Locale.of("id", "ID"), "wrong"));
    }

    @Test void blankCommandBecomesVoiceAndBlankAliasesAreDropped() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString("command: \"  \"\naliases: [\" vc \", \"\", \"  \", talk]\n");
        Settings settings = Settings.load(config);
        assertEquals("voice", settings.command());
        assertEquals(List.of("vc", "talk"), settings.aliases());
    }

    @Test void commandIsStripped() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString("command: \" chat \"\n");
        assertEquals("chat", Settings.load(config).command());
    }
}
