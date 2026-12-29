package lexicon.data;

import jakarta.annotation.PostConstruct;
import lexicon.object.WeatherLocation;
import lexicon.object.WeatherUnits;
import lexicon.utils.DatabaseConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

/**
 * HSQLDB storage for weather locations. Creates its own table on startup, like the other repositories here.
 * A location is deleted together with its player.
 */
@Repository
public class HSQLWeatherLocationDatabase implements IWeatherLocationDatabase {

    private static final Logger log = LoggerFactory.getLogger(HSQLWeatherLocationDatabase.class);
    private final String databaseUrl = DatabaseConfig.url();

    private Connection getConnection() throws SQLException {
        return DriverManager.getConnection(databaseUrl, "SA", DatabaseConfig.password());
    }

    @PostConstruct
    public void initializeSchema() {
        try (Connection connection = getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS weather_locations ("
                    + "player_id INT PRIMARY KEY, "
                    + "latitude DOUBLE NOT NULL, "
                    + "longitude DOUBLE NOT NULL, "
                    + "place_name VARCHAR(200) NOT NULL, "
                    + "units VARCHAR(10) NOT NULL, "
                    + "follow_device_location BOOLEAN DEFAULT FALSE NOT NULL, "
                    + "updated_at TIMESTAMP NOT NULL, "
                    + "FOREIGN KEY (player_id) REFERENCES PUBLIC.PLAYERS(id) ON DELETE CASCADE)");
        } catch (SQLException e) {
            log.error("Could not initialize the weather location table: {}", e.getMessage(), e);
        }
    }

    @Override
    public WeatherLocation getLocation(int playerId) {
        String sql = "SELECT * FROM weather_locations WHERE player_id = ?";
        try (Connection connection = getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, playerId);
            try (ResultSet row = statement.executeQuery()) {
                return row.next() ? toLocation(row) : null;
            }
        } catch (SQLException e) {
            throw databaseFailure("read the weather location", e);
        }
    }

    @Override
    public List<WeatherLocation> getAllLocations() {
        List<WeatherLocation> locations = new ArrayList<>();
        try (Connection connection = getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT * FROM weather_locations");
             ResultSet row = statement.executeQuery()) {
            while (row.next()) {
                locations.add(toLocation(row));
            }
            return locations;
        } catch (SQLException e) {
            throw databaseFailure("read the weather locations", e);
        }
    }

    @Override
    public void saveLocation(WeatherLocation location) {
        String sql = "MERGE INTO weather_locations AS existing "
                + "USING (VALUES(CAST(? AS INT), CAST(? AS DOUBLE), CAST(? AS DOUBLE), CAST(? AS VARCHAR(200)), "
                + "CAST(? AS VARCHAR(10)), CAST(? AS BOOLEAN), CAST(? AS TIMESTAMP))) "
                + "AS updated(player_id, latitude, longitude, place_name, units, follow_device_location, updated_at) "
                + "ON existing.player_id = updated.player_id "
                + "WHEN MATCHED THEN UPDATE SET existing.latitude = updated.latitude, "
                + "existing.longitude = updated.longitude, existing.place_name = updated.place_name, "
                + "existing.units = updated.units, existing.follow_device_location = updated.follow_device_location, "
                + "existing.updated_at = updated.updated_at "
                + "WHEN NOT MATCHED THEN INSERT (player_id, latitude, longitude, place_name, units, "
                + "follow_device_location, updated_at) VALUES (updated.player_id, updated.latitude, updated.longitude, "
                + "updated.place_name, updated.units, updated.follow_device_location, updated.updated_at)";
        try (Connection connection = getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, location.playerId());
            statement.setDouble(2, location.latitude());
            statement.setDouble(3, location.longitude());
            statement.setString(4, location.placeName());
            statement.setString(5, location.units().name());
            statement.setBoolean(6, location.followDeviceLocation());
            statement.setTimestamp(7, Timestamp.valueOf(location.updatedAt()));
            statement.executeUpdate();
        } catch (SQLException e) {
            throw databaseFailure("save the weather location", e);
        }
    }

    @Override
    public void deleteLocation(int playerId) {
        String sql = "DELETE FROM weather_locations WHERE player_id = ?";
        try (Connection connection = getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, playerId);
            statement.executeUpdate();
        } catch (SQLException e) {
            throw databaseFailure("remove the weather location", e);
        }
    }

    private static WeatherLocation toLocation(ResultSet row) throws SQLException {
        return new WeatherLocation(row.getInt("player_id"), row.getDouble("latitude"), row.getDouble("longitude"),
                row.getString("place_name"), WeatherUnits.valueOf(row.getString("units")),
                row.getBoolean("follow_device_location"), row.getTimestamp("updated_at").toLocalDateTime());
    }

    private static IllegalStateException databaseFailure(String action, SQLException cause) {
        return new IllegalStateException("Could not " + action + ": " + cause.getMessage(), cause);
    }
}
