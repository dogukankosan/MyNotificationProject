-- OPTIONAL but recommended before exposing the API to the internet:
-- a login that can only execute this app's procedures, so the API does not run as sa.
-- The API then needs "Database": { "AutoSchema": false }; run 02_schema.sql yourself on each update.
-- Run in SSMS with SQLCMD mode on, after replacing the password below.
:setvar AppPassword "CHANGE_ME"
USE master;
GO
IF N'$(AppPassword)' = N'CHANGE_ME' THROW 50000, N'Set AppPassword first.', 1;
IF SUSER_ID(N'mynotification_app') IS NULL
    CREATE LOGIN mynotification_app WITH PASSWORD = N'$(AppPassword)', CHECK_POLICY = ON, DEFAULT_DATABASE = MyNotification;
GO
USE MyNotification;
GO
IF USER_ID(N'mynotification_app') IS NULL CREATE USER mynotification_app FOR LOGIN mynotification_app;
GRANT EXECUTE ON SCHEMA::dbo TO mynotification_app;
GRANT SELECT ON dbo.Attachment TO mynotification_app;
GRANT SELECT, INSERT ON dbo.Setting TO mynotification_app;
GRANT SELECT, INSERT ON dbo.ApiKey TO mynotification_app;
GO
