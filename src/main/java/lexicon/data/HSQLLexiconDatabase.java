package lexicon.data;

import lexicon.object.Player;
import lexicon.utils.DatabaseConfig;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;

/**
 * HSQLDB implementation of the Lexicon database
 * Player management only - media files moved to HSQLMediaDatabase
 */
@Repository
public class HSQLLexiconDatabase implements ILexiconDatabase {

    private static final Logger log = LoggerFactory.getLogger(HSQLLexiconDatabase.class);

    private final String DATABASE_URL = DatabaseConfig.url();
    
    private Connection getConnection() throws SQLException {
        return DriverManager.getConnection(DATABASE_URL, "SA", DatabaseConfig.password());
    }
    
    /**
     * Make sure PLAYERS has the ROLE column. Alchemy adds it too; whichever server starts first
     * wins and the other's ALTER fails harmlessly. Existing rows get the default 'USER'.
     */
    @PostConstruct
    public void ensureRoleColumn() {
        try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE PUBLIC.PLAYERS ADD COLUMN role VARCHAR(20) DEFAULT 'USER' NOT NULL");
        } catch (SQLException ignored) {
            // column already exists, or PLAYERS has not been created yet (Alchemy creates it with ROLE)
        }
    }

    /**
     * Make sure PLAYERS has the date columns the admin user list reads. Alchemy creates PLAYERS
     * with only id/username/password/level/role, so on a database that started that way the
     * last-login stamp had nowhere to go. Each ALTER fails harmlessly when the column exists.
     */
    @PostConstruct
    public void ensureActivityColumns() {
        for (String column : new String[]{"registration_date", "last_login_date", "last_active_date"}) {
            try (Connection conn = getConnection(); Statement stmt = conn.createStatement()) {
                stmt.execute("ALTER TABLE PUBLIC.PLAYERS ADD COLUMN " + column + " TIMESTAMP");
            } catch (SQLException ignored) {
                // already there, or PLAYERS not created yet
            }
        }
    }

    // Player management methods
    @Override
    public int getNextPlayerId() {
        try (Connection conn = getConnection()) {
            String sql = "SELECT MAX(id) FROM players";
            try (PreparedStatement stmt = conn.prepareStatement(sql);
                 ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1) + 1;
                }
                return 1;
            }
        } catch (SQLException e) {
            log.error("Database error", e);
            return 1;
        }
    }
    
    @Override
    public void addPlayer(Player player) {
        try (Connection conn = getConnection()) {
            // Use only the columns that exist in the current schema
            String sql = "INSERT INTO players (id, username, password, level) VALUES (?, ?, ?, ?)";
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setInt(1, player.getId());
                stmt.setString(2, player.getUsername());
                stmt.setString(3, player.getPassword());
                stmt.setInt(4, player.getLevel());
                stmt.executeUpdate();
            }
        } catch (SQLException e) {
            log.error("Database error", e);
            throw new RuntimeException("Failed to add player: " + e.getMessage(), e);
        }
    }
    
    @Override
    public Player getPlayer(int playerId) {
        try (Connection conn = getConnection()) {
            // Use only the columns that exist in the current schema
            String sql = "SELECT id, username, password, level FROM players WHERE id = ?";
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setInt(1, playerId);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (rs.next()) {
                        return new Player(
                            rs.getInt("id"),
                            rs.getString("username"),
                            rs.getString("password"),
                            rs.getInt("level"),
                            null, // email
                            rs.getString("username"), // displayName defaults to username
                            null, // registrationDate
                            null  // lastLoginDate
                        );
                    }
                }
            }
        } catch (SQLException e) {
            log.error("Database error", e);
        }
        return null;
    }
    
    @Override
    public Player getPlayerByUsername(String username) {
        try (Connection conn = getConnection()) {
            // Use only the columns that definitely exist in the old schema
            String sql = "SELECT id, username, password, level FROM players WHERE username = ?";
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, username);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (rs.next()) {
                        return new Player(
                            rs.getInt("id"),
                            rs.getString("username"),
                            rs.getString("password"),
                            rs.getInt("level"),
                            null, // email
                            rs.getString("username"), // displayName defaults to username
                            null, // registrationDate  
                            null  // lastLoginDate
                        );
                    }
                }
            }
        } catch (SQLException e) {
            log.error("Database error", e);
        }
        return null;
    }
    
    @Override
    public Player getPlayerByEmail(String email) {
        try (Connection conn = getConnection()) {
            String sql = "SELECT * FROM players WHERE email = ?";
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, email);
                try (ResultSet rs = stmt.executeQuery()) {
                    if (rs.next()) {
                        Timestamp regTimestamp = rs.getTimestamp("registration_date");
                        Timestamp lastLoginTimestamp = rs.getTimestamp("last_login_date");
                        return new Player(
                            rs.getInt("id"),
                            rs.getString("username"),
                            rs.getString("password"),
                            rs.getInt("level"),
                            rs.getString("email"),
                            rs.getString("display_name"),
                            regTimestamp != null ? regTimestamp.toLocalDateTime() : null,
                            lastLoginTimestamp != null ? lastLoginTimestamp.toLocalDateTime() : null
                        );
                    }
                }
            }
        } catch (SQLException e) {
            log.error("Database error", e);
        }
        return null;
    }
    
    @Override
    public Collection<Player> getAllPlayers() {
        List<Player> players = new ArrayList<>();
        try (Connection conn = getConnection()) {
            // Use only the columns that definitely exist in the old schema
            String sql = "SELECT id, username, password, level FROM players ORDER BY username";
            try (PreparedStatement stmt = conn.prepareStatement(sql);
                 ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    // Create Player with just the basic fields, null for new fields
                    players.add(new Player(
                        rs.getInt("id"),
                        rs.getString("username"),
                        rs.getString("password"),
                        rs.getInt("level"),
                        null, // email
                        rs.getString("username"), // displayName defaults to username  
                        null, // registrationDate
                        null  // lastLoginDate
                    ));
                }
            }
        } catch (SQLException e) {
            log.error("Database error", e);
        }
        return players;
    }
    
    @Override
    public void updatePlayer(Player player) {
        try (Connection conn = getConnection()) {
            String sql = "UPDATE players SET username = ?, password = ?, email = ?, display_name = ?, level = ?, registration_date = ?, last_login_date = ? WHERE id = ?";
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, player.getUsername());
                stmt.setString(2, player.getPassword());
                stmt.setString(3, player.getEmail());
                stmt.setString(4, player.getDisplayName());
                stmt.setInt(5, player.getLevel());
                stmt.setTimestamp(6, player.getRegistrationDate() != null ? Timestamp.valueOf(player.getRegistrationDate()) : null);
                stmt.setTimestamp(7, player.getLastLoginDate() != null ? Timestamp.valueOf(player.getLastLoginDate()) : null);
                stmt.setInt(8, player.getId());
                stmt.executeUpdate();
            }
        } catch (SQLException e) {
            log.error("Database error", e);
        }
    }
    
    @Override
    public void deletePlayer(int playerId) {
        try (Connection conn = getConnection()) {
            String sql = "DELETE FROM players WHERE id = ?";
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setInt(1, playerId);
                stmt.executeUpdate();
            }
        } catch (SQLException e) {
            log.error("Database error", e);
        }
    }
    
    @Override
    public boolean deletePlayerAccount(int playerId) {
        String[] dependents = {
                "DELETE FROM PUBLIC.INVENTORY WHERE player_id = ?",
                "DELETE FROM PUBLIC.KNOWLEDGE_BOOK WHERE player_id = ?",
                "DELETE FROM PUBLIC.PLAYER_POTIONS WHERE player_id = ?",
        };
        try (Connection conn = getConnection()) {
            conn.setAutoCommit(false);
            try {
                for (String sql : dependents) {
                    try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                        stmt.setInt(1, playerId);
                        stmt.executeUpdate();
                    } catch (SQLException missingTable) {
                        // An Alchemy table that does not exist here holds nothing to delete.
                        if (!isMissingTable(missingTable)) throw missingTable;
                    }
                }
                int deleted;
                try (PreparedStatement stmt = conn.prepareStatement("DELETE FROM players WHERE id = ?")) {
                    stmt.setInt(1, playerId);
                    deleted = stmt.executeUpdate();
                }
                conn.commit();
                return deleted > 0;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            log.error("Could not delete account {}: {}", playerId, e.getMessage());
            return false;
        }
    }

    /** HSQLDB: "user lacks privilege or object not found" (SQL state 42501) for an unknown table. */
    private static boolean isMissingTable(SQLException e) {
        return "42501".equals(e.getSQLState()) || String.valueOf(e.getMessage()).contains("object not found");
    }

    @Override
    public void updatePlayerPassword(int playerId, String hashedPassword) {
        try (Connection conn = getConnection()) {
            String sql = "UPDATE players SET password = ? WHERE id = ?";
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, hashedPassword);
                stmt.setInt(2, playerId);
                stmt.executeUpdate();
            }
        } catch (SQLException e) {
            log.error("Database error", e);
        }
    }

    @Override
    public void updatePlayerLastLogin(int playerId, LocalDateTime lastLoginDate) {
        try (Connection conn = getConnection()) {
            String sql = "UPDATE players SET last_login_date = ? WHERE id = ?";
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setTimestamp(1, lastLoginDate != null ? Timestamp.valueOf(lastLoginDate) : null);
                stmt.setInt(2, playerId);
                stmt.executeUpdate();
            }
        } catch (SQLException e) {
            log.error("Database error", e);
        }
    }
    
    
    @Override
    public void updatePlayerLastActive(int playerId, LocalDateTime lastActiveDate) {
        try (Connection conn = getConnection();
             PreparedStatement stmt = conn.prepareStatement("UPDATE players SET last_active_date = ? WHERE id = ?")) {
            stmt.setTimestamp(1, lastActiveDate != null ? Timestamp.valueOf(lastActiveDate) : null);
            stmt.setInt(2, playerId);
            stmt.executeUpdate();
        } catch (SQLException e) {
            log.error("Could not record activity for player id {}: {}", playerId, e.getMessage());
        }
    }

    @Override
    public List<lexicon.object.PlayerActivity> getPlayerActivity() {
        List<lexicon.object.PlayerActivity> rows = new ArrayList<>();
        String sql = "SELECT id, username, role, registration_date, last_login_date, last_active_date FROM players ORDER BY id";
        try (Connection conn = getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                rows.add(new lexicon.object.PlayerActivity(
                        rs.getInt("id"),
                        rs.getString("username"),
                        rs.getString("role"),
                        toLocal(rs.getTimestamp("registration_date")),
                        toLocal(rs.getTimestamp("last_login_date")),
                        toLocal(rs.getTimestamp("last_active_date"))));
            }
        } catch (SQLException e) {
            log.error("Database error", e);
        }
        return rows;
    }

    private static LocalDateTime toLocal(Timestamp t) {
        return t != null ? t.toLocalDateTime() : null;
    }

    @Override
    public String getPlayerRole(int playerId) {
        try (Connection conn = getConnection();
             PreparedStatement stmt = conn.prepareStatement("SELECT role FROM players WHERE id = ?")) {
            stmt.setInt(1, playerId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getString("role") : null;
            }
        } catch (SQLException e) {
            log.error("Database error", e);
            return null;
        }
    }

    @Override
    public void setPlayerRole(int playerId, String role) {
        try (Connection conn = getConnection();
             PreparedStatement stmt = conn.prepareStatement("UPDATE players SET role = ? WHERE id = ?")) {
            stmt.setString(1, role);
            stmt.setInt(2, playerId);
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Failed to set role: " + e.getMessage(), e);
        }
    }

    @Override
    public int countPlayersWithRole(String role) {
        try (Connection conn = getConnection();
             PreparedStatement stmt = conn.prepareStatement("SELECT COUNT(*) FROM players WHERE role = ?")) {
            stmt.setString(1, role);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            log.error("Database error", e);
            return 0;
        }
    }

    @Override
    public boolean playerExists(String username) {
        return getPlayerByUsername(username) != null;
    }
    
    @Override
    public boolean emailExists(String email) {
        return getPlayerByEmail(email) != null;
    }
}
