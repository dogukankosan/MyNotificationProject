-- Tables, indexes and procedures. The API runs this itself on start. Safe to re-run.
-- Title, Note and FileName hold AES-256-GCM ciphertext; the key exists only in the API's configuration.
SET ANSI_NULLS, QUOTED_IDENTIFIER ON;
GO
-- Version 1.0 stored plain text. Its empty tables are replaced; tables with data are never touched.
IF EXISTS (SELECT 1 FROM sys.columns WHERE object_id = OBJECT_ID(N'dbo.Task') AND name = N'Title' AND system_type_id = TYPE_ID(N'nvarchar'))
BEGIN
    IF EXISTS (SELECT 1 FROM dbo.Task)
        THROW 50001, N'dbo.Task holds unencrypted 1.0 data. Move it to a new database first.', 1;
    DROP TABLE dbo.Attachment;
    DROP TABLE dbo.Task;
END
GO
IF OBJECT_ID(N'dbo.Task') IS NULL
CREATE TABLE dbo.Task
(
    -- Narrow, ever-increasing clustered key: no page splits from client-generated GUIDs.
    Seq            bigint IDENTITY(1,1) NOT NULL,
    Id             uniqueidentifier NOT NULL,
    Title          varbinary(1000)  NOT NULL,
    Note           varbinary(max)   NULL,
    Status         tinyint          NOT NULL,   -- 0 = pending, 1 = done
    IsImportant    bit              NOT NULL,
    RemindAtUtc    datetime2(3)     NULL,
    CreatedAtUtc   datetime2(3)     NOT NULL,
    UpdatedAtUtc   datetime2(3)     NOT NULL,
    CompletedAtUtc datetime2(3)     NULL,
    IsDeleted      bit              NOT NULL,
    RowVer         rowversion       NOT NULL,
    CONSTRAINT PK_Task PRIMARY KEY CLUSTERED (Seq),
    CONSTRAINT UQ_Task_Id UNIQUE NONCLUSTERED (Id),
    CONSTRAINT CK_Task_Status CHECK (Status IN (0, 1)),
    INDEX UX_Task_RowVer UNIQUE NONCLUSTERED (RowVer)
);
GO
IF OBJECT_ID(N'dbo.Attachment') IS NULL
CREATE TABLE dbo.Attachment
(
    Seq          bigint IDENTITY(1,1) NOT NULL,
    Id           uniqueidentifier NOT NULL,
    TaskId       uniqueidentifier NOT NULL,
    FileName     varbinary(900)   NOT NULL,
    ContentType  varchar(100)     NOT NULL,
    SizeBytes    bigint           NOT NULL,
    CreatedAtUtc datetime2(3)     NOT NULL,
    IsDeleted    bit              NOT NULL CONSTRAINT DF_Attachment_IsDeleted DEFAULT (0),
    RowVer       rowversion       NOT NULL,
    CONSTRAINT PK_Attachment PRIMARY KEY CLUSTERED (Seq),
    CONSTRAINT UQ_Attachment_Id UNIQUE NONCLUSTERED (Id),
    CONSTRAINT FK_Attachment_Task FOREIGN KEY (TaskId) REFERENCES dbo.Task (Id),
    INDEX IX_Attachment_TaskId NONCLUSTERED (TaskId),
    INDEX UX_Attachment_RowVer UNIQUE NONCLUSTERED (RowVer)
);
GO
IF OBJECT_ID(N'dbo.ApiKey') IS NULL
CREATE TABLE dbo.ApiKey
(
    Id           int IDENTITY(1,1) NOT NULL CONSTRAINT PK_ApiKey PRIMARY KEY CLUSTERED,
    Name         nvarchar(100) NOT NULL,
    KeyHash      binary(32)    NOT NULL CONSTRAINT UQ_ApiKey_KeyHash UNIQUE,   -- SHA-256, the key itself is never stored
    CreatedAtUtc datetime2(3)  NOT NULL CONSTRAINT DF_ApiKey_Created DEFAULT (SYSUTCDATETIME()),
    RevokedAtUtc datetime2(3)  NULL
);
GO
-- Small values the API needs across restarts, such as the check that the configured encryption key is the right one.
IF OBJECT_ID(N'dbo.Setting') IS NULL
CREATE TABLE dbo.Setting
(
    Name  varchar(50)    NOT NULL CONSTRAINT PK_Setting PRIMARY KEY CLUSTERED,
    Value varbinary(500) NOT NULL
);
GO
-- Failed API requests. Never holds titles, notes, file names or keys.
IF OBJECT_ID(N'dbo.ErrorLog') IS NULL
CREATE TABLE dbo.ErrorLog
(
    Id         bigint IDENTITY(1,1) NOT NULL CONSTRAINT PK_ErrorLog PRIMARY KEY CLUSTERED,
    AtUtc      datetime2(3)   NOT NULL,
    StatusCode smallint       NOT NULL,
    Method     varchar(10)    NOT NULL,
    Path       nvarchar(200)  NOT NULL,
    DurationMs int            NOT NULL,
    RemoteIp   varchar(45)    NULL,
    Message    nvarchar(1000) NULL,
    Exception  nvarchar(max)  NULL,
    INDEX IX_ErrorLog_AtUtc NONCLUSTERED (AtUtc)
);
GO
-- Turkish date and time for reading, whatever time zone and language the server has.
IF COL_LENGTH(N'dbo.ErrorLog', N'TurkeyTime') IS NULL
ALTER TABLE dbo.ErrorLog ADD TurkeyTime AS
    CONVERT(char(10), CONVERT(datetime2(0), AtUtc AT TIME ZONE 'UTC' AT TIME ZONE 'Turkey Standard Time'), 104) + ' ' +
    CONVERT(char(8), CONVERT(datetime2(0), AtUtc AT TIME ZONE 'UTC' AT TIME ZONE 'Turkey Standard Time'), 108);
GO
-- Adds a batch and removes entries older than 30 days.
CREATE OR ALTER PROCEDURE dbo.usp_ErrorLog_Write @Json nvarchar(max)
AS
BEGIN
    SET NOCOUNT, XACT_ABORT ON;
    INSERT dbo.ErrorLog (AtUtc, StatusCode, Method, Path, DurationMs, RemoteIp, Message, Exception)
    SELECT AtUtc, StatusCode, Method, Path, DurationMs, RemoteIp, Message, Exception
    FROM OPENJSON(@Json) WITH
    (
        AtUtc datetime2(3), StatusCode smallint, Method varchar(10), Path nvarchar(200), DurationMs int,
        RemoteIp varchar(45), Message nvarchar(1000), Exception nvarchar(max)
    );
    DELETE TOP (1000) FROM dbo.ErrorLog WHERE AtUtc < DATEADD(DAY, -30, SYSUTCDATETIME());
END
GO
-- Last write wins on UpdatedAtUtc. Re-sending the same batch is a no-op.
CREATE OR ALTER PROCEDURE dbo.usp_Task_Upsert @Json nvarchar(max)
AS
BEGIN
    SET NOCOUNT, XACT_ABORT ON;

    CREATE TABLE #Incoming
    (
        Id uniqueidentifier NOT NULL PRIMARY KEY, Title varbinary(1000) NOT NULL, Note varbinary(max) NULL,
        Status tinyint NOT NULL, IsImportant bit NOT NULL, RemindAtUtc datetime2(3) NULL,
        CreatedAtUtc datetime2(3) NOT NULL, UpdatedAtUtc datetime2(3) NOT NULL,
        CompletedAtUtc datetime2(3) NULL, IsDeleted bit NOT NULL
    );

    INSERT #Incoming
    SELECT Id, Title, Note, Status, IsImportant, RemindAtUtc, CreatedAtUtc, UpdatedAtUtc, CompletedAtUtc, IsDeleted
    FROM OPENJSON(@Json) WITH
    (
        Id uniqueidentifier, Title varbinary(1000), Note varbinary(max), Status tinyint, IsImportant bit,
        RemindAtUtc datetime2(3), CreatedAtUtc datetime2(3), UpdatedAtUtc datetime2(3),
        CompletedAtUtc datetime2(3), IsDeleted bit
    );

    BEGIN TRANSACTION;
    -- One writer at a time: overlapping range locks from parallel batches would deadlock.
    EXEC sys.sp_getapplock @Resource = N'MyNotification.Write', @LockMode = 'Exclusive';

    UPDATE t
    SET Title = i.Title, Note = i.Note, Status = i.Status, IsImportant = i.IsImportant,
        RemindAtUtc = i.RemindAtUtc, UpdatedAtUtc = i.UpdatedAtUtc,
        CompletedAtUtc = i.CompletedAtUtc, IsDeleted = i.IsDeleted
    FROM dbo.Task AS t WITH (UPDLOCK, SERIALIZABLE)
    JOIN #Incoming AS i ON i.Id = t.Id
    WHERE i.UpdatedAtUtc > t.UpdatedAtUtc;

    INSERT dbo.Task (Id, Title, Note, Status, IsImportant, RemindAtUtc, CreatedAtUtc, UpdatedAtUtc, CompletedAtUtc, IsDeleted)
    SELECT i.Id, i.Title, i.Note, i.Status, i.IsImportant, i.RemindAtUtc, i.CreatedAtUtc, i.UpdatedAtUtc, i.CompletedAtUtc, i.IsDeleted
    FROM #Incoming AS i
    WHERE NOT EXISTS (SELECT 1 FROM dbo.Task AS t WITH (UPDLOCK, SERIALIZABLE) WHERE t.Id = i.Id);

    COMMIT;
END
GO
-- Returns every change after @Since, at most about @PageSize rows per table.
CREATE OR ALTER PROCEDURE dbo.usp_Sync_Pull @Since bigint, @PageSize int
AS
BEGIN
    SET NOCOUNT ON;

    -- Rows from still-open transactions have a rowversion at or above MIN_ACTIVE_ROWVERSION();
    -- stopping below it means the cursor can never step over an uncommitted change.
    DECLARE @From binary(8) = CONVERT(binary(8), @Since),
            @Max  bigint    = CONVERT(bigint, MIN_ACTIVE_ROWVERSION()) - 1;
    DECLARE @To binary(8) = CONVERT(binary(8), @Max), @PageEnd binary(8);

    SELECT @PageEnd = RowVer FROM dbo.Task WHERE RowVer > @From AND RowVer <= @To
    ORDER BY RowVer OFFSET @PageSize - 1 ROWS FETCH NEXT 1 ROWS ONLY;
    IF @PageEnd IS NOT NULL SET @To = @PageEnd;

    SET @PageEnd = NULL;
    SELECT @PageEnd = RowVer FROM dbo.Attachment WHERE RowVer > @From AND RowVer <= @To
    ORDER BY RowVer OFFSET @PageSize - 1 ROWS FETCH NEXT 1 ROWS ONLY;
    IF @PageEnd IS NOT NULL SET @To = @PageEnd;

    SELECT CONVERT(bigint, @To) AS [Cursor],
           CONVERT(bit, IIF(CONVERT(bigint, @To) < @Max, 1, 0)) AS HasMore;

    SELECT Id, Title, Note, Status, IsImportant, RemindAtUtc, CreatedAtUtc, UpdatedAtUtc, CompletedAtUtc, IsDeleted
    FROM dbo.Task WHERE RowVer > @From AND RowVer <= @To ORDER BY RowVer
    OPTION (RECOMPILE);

    SELECT Id, TaskId, FileName, ContentType, SizeBytes, CreatedAtUtc, IsDeleted
    FROM dbo.Attachment WHERE RowVer > @From AND RowVer <= @To ORDER BY RowVer
    OPTION (RECOMPILE);
END
GO
CREATE OR ALTER PROCEDURE dbo.usp_Attachment_Insert
    @Id uniqueidentifier, @TaskId uniqueidentifier, @FileName varbinary(900), @ContentType varchar(100),
    @SizeBytes bigint, @CreatedAtUtc datetime2(3)
AS
BEGIN
    SET NOCOUNT, XACT_ABORT ON;
    BEGIN TRANSACTION;
    -- One writer at a time: overlapping range locks from parallel batches would deadlock.
    EXEC sys.sp_getapplock @Resource = N'MyNotification.Write', @LockMode = 'Exclusive';
    INSERT dbo.Attachment (Id, TaskId, FileName, ContentType, SizeBytes, CreatedAtUtc)
    SELECT @Id, @TaskId, @FileName, @ContentType, @SizeBytes, @CreatedAtUtc
    WHERE NOT EXISTS (SELECT 1 FROM dbo.Attachment WITH (UPDLOCK, SERIALIZABLE) WHERE Id = @Id);
    COMMIT;
END
GO
CREATE OR ALTER PROCEDURE dbo.usp_Attachment_Delete @Json nvarchar(max)
AS
BEGIN
    SET NOCOUNT, XACT_ABORT ON;
    BEGIN TRANSACTION;
    -- One writer at a time: overlapping range locks from parallel batches would deadlock.
    EXEC sys.sp_getapplock @Resource = N'MyNotification.Write', @LockMode = 'Exclusive';
    UPDATE a SET IsDeleted = 1
    FROM dbo.Attachment AS a
    JOIN OPENJSON(@Json) WITH (Id uniqueidentifier '$') AS j ON j.Id = a.Id
    WHERE a.IsDeleted = 0;
    COMMIT;
END
GO
