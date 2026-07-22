package cn.isekai.keycloak.avatar.testutil;

import org.keycloak.Config;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Minimal map-backed stub of {@link org.keycloak.Config.Scope} for unit tests.
 * <p>
 * {@code Config.Scope} is a plain interface with no test-friendly implementation
 * available outside a running Keycloak server, and this project deliberately
 * avoids Mockito, so this hand-written stub backs every key/value lookup with a
 * simple {@link Map}.
 */
public class MapConfigScope implements Config.Scope {
    private final Map<String, String> values = new HashMap<>();

    public MapConfigScope set(String key, String value) {
        values.put(key, value);
        return this;
    }

    @Override
    public String get(String key) {
        return values.get(key);
    }

    @Override
    public String get(String key, String defaultValue) {
        return values.getOrDefault(key, defaultValue);
    }

    @Override
    public String[] getArray(String key) {
        String value = values.get(key);
        return value == null ? null : value.split(",");
    }

    @Override
    public Integer getInt(String key, Integer defaultValue) {
        String value = values.get(key);
        return value == null ? defaultValue : Integer.valueOf(value);
    }

    @Override
    public Long getLong(String key, Long defaultValue) {
        String value = values.get(key);
        return value == null ? defaultValue : Long.valueOf(value);
    }

    @Override
    public Boolean getBoolean(String key, Boolean defaultValue) {
        String value = values.get(key);
        return value == null ? defaultValue : Boolean.valueOf(value);
    }

    @Override
    public Config.Scope scope(String... scope) {
        return this;
    }

    @Override
    @SuppressWarnings("deprecation") // required override; Config.Scope#getPropertyNames is deprecated upstream
    public Set<String> getPropertyNames() {
        return Collections.unmodifiableSet(values.keySet());
    }

    @Override
    public Config.Scope root() {
        return this;
    }
}
