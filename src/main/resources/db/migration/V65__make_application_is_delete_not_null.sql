ALTER TABLE application
    MODIFY COLUMN is_delete BIT(1) NOT NULL DEFAULT b'0';
