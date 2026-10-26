package io.github.voicegate.paper;

import com.viaversion.viaversion.api.Via;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;
import org.geysermc.cumulus.form.CustomForm;
import org.geysermc.floodgate.api.FloodgateApi;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Asks a player for the code shown on the page, with the best screen their client has. */
final class CodePrompt {
    static final int UNKNOWN = -1;
    /** 1.21.6, the first client version with dialogs. */
    static final int DIALOG_PROTOCOL = 771;
    // Not \d, which also matches digits of other scripts.
    private static final Pattern CODE = Pattern.compile("[0-9]{6}");
    private static final String INPUT = "code";

    enum Kind { FORM, DIALOG, CHAT }

    /** What the server knows about a player's client. */
    interface Client {
        boolean bedrock(UUID player);

        /** The client's protocol version, or {@link #UNKNOWN}. */
        int protocol(UUID player);
    }

    /** Texts of the form or dialog. */
    record Texts(String title, String label, String button) { }

    private CodePrompt() { }

    static Kind choose(Client client, UUID player) {
        if (client.bedrock(player)) return Kind.FORM;
        int protocol = client.protocol(player);
        // Unknown means no ViaVersion, so the client speaks the server's version, and every supported server has dialogs.
        return protocol == UNKNOWN || protocol >= DIALOG_PROTOCOL ? Kind.DIALOG : Kind.CHAT;
    }

    /** The code without spaces, or null unless that is exactly six digits. */
    static String code(String typed) {
        if (typed == null) return null;
        String code = typed.replaceAll("\\s", "");
        return CODE.matcher(code).matches() ? code : null;
    }

    /** {@code submit} gets what the player typed, on any thread. */
    static void dialog(Player player, Texts texts, Consumer<String> submit) {
        DialogAction action = DialogAction.customClick((response, audience) -> {
            String typed = response.getText(INPUT);
            if (typed != null) submit.accept(typed);
        }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build());
        player.showDialog(Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text(texts.title()))
                        // Paper's default max length (32 characters) is kept, so a code pasted with spaces still reaches code().
                        .inputs(List.of(DialogInput.text(INPUT, Component.text(texts.label())).build()))
                        .build())
                .type(DialogType.notice(ActionButton.builder(Component.text(texts.button())).action(action).build()))));
    }

    /** The only Floodgate calls; touched only after checking that Floodgate is enabled, so VoiceGate runs without it. */
    static final class Floodgate {
        private Floodgate() { }

        static boolean bedrock(UUID player) {
            return FloodgateApi.getInstance().isFloodgatePlayer(player);
        }

        /** {@code submit} gets what the player typed, on Floodgate's thread. */
        static void form(UUID player, Texts texts, Consumer<String> submit) {
            FloodgateApi.getInstance().sendForm(player, CustomForm.builder()
                    .title(texts.title())
                    .input(texts.label())
                    .validResultHandler(response -> submit.accept(response.asInput(0)))
                    .build());
        }
    }

    /** The only ViaVersion call; touched only after checking that ViaVersion is enabled. */
    static final class ViaVersion {
        private ViaVersion() { }

        static int protocol(UUID player) {
            ProtocolVersion version = Via.getAPI().getPlayerProtocolVersion(player);
            return version == null ? UNKNOWN : version.getVersion();
        }
    }
}
