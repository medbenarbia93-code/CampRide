package tn.esprit.campride.payment.dto;

import java.time.LocalDateTime;

public class DatabaseStatusResponse {

    private boolean connected;
    private String databaseName;
    private String databaseProductName;
    private String databaseProductVersion;
    private String jdbcUrl;
    private long paiementCount;
    private long remboursementCount;
    private String message;
    private LocalDateTime timestamp;

    public DatabaseStatusResponse() {
        this.timestamp = LocalDateTime.now();
    }

    public boolean isConnected() {
        return connected;
    }

    public void setConnected(boolean connected) {
        this.connected = connected;
    }

    public String getDatabaseName() {
        return databaseName;
    }

    public void setDatabaseName(String databaseName) {
        this.databaseName = databaseName;
    }

    public String getDatabaseProductName() {
        return databaseProductName;
    }

    public void setDatabaseProductName(String databaseProductName) {
        this.databaseProductName = databaseProductName;
    }

    public String getDatabaseProductVersion() {
        return databaseProductVersion;
    }

    public void setDatabaseProductVersion(String databaseProductVersion) {
        this.databaseProductVersion = databaseProductVersion;
    }

    public String getJdbcUrl() {
        return jdbcUrl;
    }

    public void setJdbcUrl(String jdbcUrl) {
        this.jdbcUrl = jdbcUrl;
    }

    public long getPaiementCount() {
        return paiementCount;
    }

    public void setPaiementCount(long paiementCount) {
        this.paiementCount = paiementCount;
    }

    public long getRemboursementCount() {
        return remboursementCount;
    }

    public void setRemboursementCount(long remboursementCount) {
        this.remboursementCount = remboursementCount;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public LocalDateTime getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(LocalDateTime timestamp) {
        this.timestamp = timestamp;
    }
}

