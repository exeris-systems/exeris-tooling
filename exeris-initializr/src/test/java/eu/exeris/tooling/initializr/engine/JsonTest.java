package eu.exeris.tooling.initializr.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JsonTest {

    @Test
    @DisplayName("writes sorted keys, two-space indent, string arrays on one line, and ends in one LF")
    void writes() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("z", 1);
        value.put("a", List.of("x", "y"));
        value.put("m", Map.of("flag", true, "text", "q\"\\\n\u0001é"));
        value.put("e", List.of());
        value.put("o", List.of(Map.of("k", 2)));
        assertThat(Json.write(value)).isEqualTo("""
                {
                  "a": ["x", "y"],
                  "e": [],
                  "m": {
                    "flag": true,
                    "text": "q\\"\\\\\\n\\u0001é"
                  },
                  "o": [
                    {
                      "k": 2
                    }
                  ],
                  "z": 1
                }
                """);
    }

    @Test
    @DisplayName("reads what it writes")
    void roundTrip() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("n", -12);
        value.put("s", "tab\there \u00e9 \u2028");
        value.put("l", List.of(true, false, "x"));
        value.put("o", Map.of());
        assertThat(Json.parse(Json.write(value))).isEqualTo(value);
    }

    @Test
    @DisplayName("reads escapes, whitespace and unicode escapes")
    void reads() {
        assertThat(Json.parse(" { \"a\\/b\" : \"\\u00e9\\n\" , \"c\" : [ 1 , 0 ] } "))
                .isEqualTo(Map.of("a/b", "é\n", "c", List.of(1, 0)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "{\"a\": null}", "1.5", "1e3", "01", "-", "99999999999", "tru", "[1,]",
        "{\"a\":1,}", "{\"a\" 1}", "{a: 1}", "[1 2]", "{} x", "\"open", "\"\\x\"", "\"\\u12\"", "\"\\u12g4\"",
        "\"a\nb\"", "{\"a\":1,\"a\":2}", "[[[[[[[[[[[[[[[[[1]]]]]]]]]]]]]]]]]", "'a'"})
    @DisplayName("refuses what is not JSON of the subset, naming where")
    void refuses(String text) {
        assertThatThrownBy(() -> Json.parse(text)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("offset");
    }

    @Test
    @DisplayName("refuses to write a value of another type")
    void refusesToWrite() {
        assertThatThrownBy(() -> Json.write(1.5)).isInstanceOf(IllegalArgumentException.class);
        Map<Integer, Integer> numberKeys = Map.of(1, 2);
        assertThatThrownBy(() -> Json.write(numberKeys)).isInstanceOf(IllegalArgumentException.class);
    }
}
