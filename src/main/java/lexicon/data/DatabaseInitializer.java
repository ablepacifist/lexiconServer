package lexicon.data;

import lexicon.utils.DatabaseConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Initializes the database schema for Lexicon media files
 * Runs automatically on application startup
 */
@Component
public class DatabaseInitializer {

    private final String DATABASE_URL = DatabaseConfig.url();
    
    @PostConstruct
    public void initializeSchema() {
        System.out.println("Initializing Lexicon media database schema...");
        try {
            // Read schema.sql from resources
            ClassPathResource resource = new ClassPathResource("schema.sql");
            String sql;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
                sql = reader.lines().collect(Collectors.joining("\n"));
            }
            
            // Execute schema creation
            try (Connection conn = DriverManager.getConnection(DATABASE_URL, "SA", DatabaseConfig.password());
                 Statement stmt = conn.createStatement()) {
                
                for (String statement : statements(sql)) {
                    stmt.execute(statement);
                }
                
                System.out.println("✓ Lexicon media database schema initialized successfully");
            }
            
        } catch (Exception e) {
            System.err.println("⚠ Warning: Could not initialize database schema: " + e.getMessage());
            e.printStackTrace();
            // Don't throw - let the application start anyway
        }
    }

    /** The single statements of a script. Comments go first: they may stand above a statement and contain semicolons. */
    static List<String> statements(String sql) {
        return Arrays.stream(sql.replaceAll("--[^\n]*", "").split(";"))
                .map(String::trim)
                .filter(statement -> !statement.isEmpty())
                .toList();
    }
}
