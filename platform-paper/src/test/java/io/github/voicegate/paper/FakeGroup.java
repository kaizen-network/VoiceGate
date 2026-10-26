package io.github.voicegate.paper;

import de.maxhenkel.voicechat.api.Group;

import java.util.UUID;

/** A Simple Voice Chat group for the tests; unlike the real API, the test can read its password. */
record FakeGroup(UUID id, String name, String password, boolean persistent, boolean hidden, Group.Type type) implements Group {
    @Override public String getName() {
        return name;
    }

    @Override public boolean hasPassword() {
        return password != null;
    }

    @Override public UUID getId() {
        return id;
    }

    @Override public boolean isPersistent() {
        return persistent;
    }

    @Override public boolean isHidden() {
        return hidden;
    }

    @Override public Group.Type getType() {
        return type;
    }

    static final class Builder implements Group.Builder {
        private String name;
        private String password;
        private boolean persistent;
        private boolean hidden;
        private Group.Type type = Group.Type.NORMAL;

        @Override public Group.Builder setId(UUID id) {
            throw new UnsupportedOperationException();
        }

        // SVC's convertGroupName.
        @Override public Group.Builder setName(String name) {
            name = name.replaceAll("[\\n\\r\\t]", "").replaceFirst("^\\s+", "");
            this.name = name.length() > 16 ? name.substring(0, 16) : name;
            return this;
        }

        @Override public Group.Builder setPassword(String password) {
            this.password = password;
            return this;
        }

        @Override public Group.Builder setPersistent(boolean persistent) {
            this.persistent = persistent;
            return this;
        }

        @Override public Group.Builder setHidden(boolean hidden) {
            this.hidden = hidden;
            return this;
        }

        @Override public Group.Builder setType(Group.Type type) {
            this.type = type;
            return this;
        }

        // SVC's name rule; like SVC, building does not add the group to the server.
        @Override public Group build() {
            if (name == null || !name.matches("^[^\\p{C}\\s][^\\p{C}]{0,23}$")) throw new IllegalStateException("Invalid group name");
            return new FakeGroup(UUID.randomUUID(), name, password, persistent, hidden, type);
        }
    }
}
