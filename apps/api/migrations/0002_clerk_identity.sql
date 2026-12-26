-- Accounts are now identified by their Clerk user ID instead of a raw Google subject ID.
-- Google (and any other provider) sign-in still works, but is handled inside Clerk.
--
-- NOTE: this renames the column; it does not translate values. A row created by the old direct
-- Google sign-in keeps its Google subject and will not match any Clerk user.

ALTER TABLE users RENAME COLUMN google_sub TO clerk_user_id;
