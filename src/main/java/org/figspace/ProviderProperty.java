package org.figspace;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ProviderProperty {

    public enum Type {
        TEXT,
        FILE,
        DIRECTORY,
        CHECKBOX,
        SLIDER,
        SLIDER_NUMFIELD,
        COLOR,
        TEXTAREA,
        SELECT,
        HIDDEN
    }

    private final String key;
    private final String label;
    private final Type type;
    private final String defaultValue;
    private final List<String> options;

    public ProviderProperty(String key, String label, Type type, String defaultValue) {
        this(key, label, type, defaultValue, Collections.emptyList());
    }

    public ProviderProperty(String key, String label, Type type, String defaultValue, List<String> options) {
        this.key = key;
        this.label = label;
        this.type = type;
        this.defaultValue = defaultValue;
        this.options = options == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(options));
    }

    public String getKey() {
        return key;
    }

    public String getLabel() {
        return label;
    }

    public Type getType() {
        return type;
    }

    public String getDefaultValue() {
        return defaultValue;
    }

    public List<String> getOptions() {
        return options;
    }
}
