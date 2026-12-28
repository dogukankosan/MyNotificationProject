-- Creates an API key for the phone. Run in the live database; copy the result, it cannot be shown again.
SET QUOTED_IDENTIFIER ON; -- required by the xml call below; sqlcmd turns it off
GO
SET NOCOUNT ON;
DECLARE @Random varbinary(32) = CRYPT_GEN_RANDOM(32), @Key varchar(43);
-- base64url without padding: the format ApiKeyService expects
SET @Key = REPLACE(REPLACE(REPLACE(CAST(N'' AS xml).value('xs:base64Binary(sql:variable("@Random"))', 'varchar(44)'), '+', '-'), '/', '_'), '=', '');
INSERT dbo.ApiKey (Name, KeyHash) VALUES (N'telefon', HASHBYTES('SHA2_256', @Key));
SELECT @Key AS ApiKey;
