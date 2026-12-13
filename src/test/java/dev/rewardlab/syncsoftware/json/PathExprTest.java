package dev.rewardlab.syncsoftware.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class PathExprTest {

    @Test
    void parsesNamesOutermostFirst() {
        assertThat(PathExpr.parse("$.customer.id").names()).containsExactly("customer", "id");
    }

    @Test
    void rejectsTextThatIsNotAPath() {
        assertThatThrownBy(() -> PathExpr.parse("customer")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsEmptyNamesAndOtherCharacters() {
        for (String invalid : new String[] {"$.", "$.a..b", "$.a-b", "$.a.", "$. a", "$"}) {
            assertThatThrownBy(() -> PathExpr.parse(invalid)).as(invalid).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void findsNestedFields() throws IOException {
        JsonNode body = Json.parse("{\"a\":{\"b\":7}}");
        assertThat(PathExpr.parse("$.a.b").find(body).asInt()).isEqualTo(7);
    }

    @Test
    void returnsNullWhenAFieldIsMissing() throws IOException {
        JsonNode body = Json.parse("{\"a\":{\"b\":7}}");
        assertThat(PathExpr.parse("$.a.c").find(body)).isNull();
        assertThat(PathExpr.parse("$.x").find(body)).isNull();
    }

    @Test
    void returnsNullWhenAnIntermediateValueIsNotAnObject() throws IOException {
        JsonNode body = Json.parse("{\"a\":[1,2]}");
        assertThat(PathExpr.parse("$.a.b").find(body)).isNull();
    }

    @Test
    void findsAFieldThatHoldsJsonNull() throws IOException {
        JsonNode body = Json.parse("{\"a\":null}");
        assertThat(PathExpr.parse("$.a").find(body)).isNotNull();
        assertThat(PathExpr.parse("$.a").find(body).isNull()).isTrue();
    }

    @Test
    void looksLikePathChecksOnlyThePrefix() {
        assertThat(PathExpr.looksLikePath("$.a")).isTrue();
        assertThat(PathExpr.looksLikePath("kafka")).isFalse();
    }

    @Test
    void printsTheSameTextItWasParsedFrom() {
        assertThat(PathExpr.parse("$.a.b").toString()).isEqualTo("$.a.b");
    }
}
