CREATE SCHEMA IF NOT EXISTS dbo;
CREATE TABLE IF NOT EXISTS dbo.usage_sharing_installation (
    id INT NOT NULL PRIMARY KEY,
    installation_id VARCHAR(36) NOT NULL
);
