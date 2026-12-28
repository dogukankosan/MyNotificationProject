-- Creates the MyNotification database. Safe to re-run: does nothing if it already exists.
USE master;
GO
IF DB_ID(N'MyNotification') IS NULL
    CREATE DATABASE MyNotification
    ON PRIMARY (
        NAME = N'MyNotification',
        FILENAME = N'D:\Program Files\Microsoft SQL Server\MSSQL17.SQL2025\MSSQL\DATA\MyNotification.mdf',
        SIZE = 64MB, FILEGROWTH = 64MB)
    LOG ON (
        NAME = N'MyNotification_log',
        FILENAME = N'D:\Program Files\Microsoft SQL Server\MSSQL17.SQL2025\MSSQL\DATA\MyNotification_log.ldf',
        SIZE = 64MB, FILEGROWTH = 64MB)
    COLLATE Turkish_100_CI_AS;
GO
-- SIMPLE: the log is not kept, so point-in-time restore needs regular full/differential backups.
ALTER DATABASE MyNotification SET RECOVERY SIMPLE;
ALTER DATABASE MyNotification SET READ_COMMITTED_SNAPSHOT ON WITH ROLLBACK IMMEDIATE;
ALTER DATABASE MyNotification SET QUERY_STORE = ON (OPERATION_MODE = READ_WRITE);
ALTER DATABASE MyNotification SET AUTO_CLOSE OFF;
GO
