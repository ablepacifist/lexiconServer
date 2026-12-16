package lexicon.data;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseInitializerTest {

    @Test
    void aCommentAboveAStatementOrWithASemicolonChangesNothing() {
        assertEquals(List.of("CREATE TABLE a (id INT, \n b INT)", "SELECT 1"), DatabaseInitializer.statements(
                "-- first; table\nCREATE TABLE a (id INT, -- the id; unique\n b INT);\n\n-- then\nSELECT 1;\n-- end"));
    }

    /** Tables with a comment above them used to be skipped, so push_subscriptions never existed. */
    @Test
    void everyTableInTheSchemaIsCreatedOnAnEmptyDatabase() throws Exception {
        String sql = new ClassPathResource("schema.sql").getContentAsString(StandardCharsets.UTF_8);
        Set<String> expectedTables = new HashSet<>();
        Matcher matcher = Pattern.compile("CREATE TABLE IF NOT EXISTS (\\w+)").matcher(sql);
        while (matcher.find()) {
            expectedTables.add(matcher.group(1).toUpperCase());
        }
        assertTrue(expectedTables.contains("PUSH_SUBSCRIPTIONS"));

        try (Connection connection = DriverManager.getConnection("jdbc:hsqldb:mem:schema-test", "SA", "");
             Statement statement = connection.createStatement()) {
            for (int run = 1; run <= 2; run++) { // the second run is a restart on the same database
                for (String schemaStatement : DatabaseInitializer.statements(sql)) {
                    statement.execute(schemaStatement);
                }
            }
            assertEquals(expectedTables, tables(statement));
        }
    }

    private static Set<String> tables(Statement statement) throws SQLException {
        Set<String> tables = new HashSet<>();
        try (ResultSet rows = statement.executeQuery(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'PUBLIC'")) {
            while (rows.next()) {
                tables.add(rows.getString(1));
            }
        }
        return tables;
    }
}
