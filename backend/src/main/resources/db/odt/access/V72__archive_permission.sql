-- odt.issue.archive (archive and restore issues, ADR-39) joins the catalogue: the role admin of every scheme gets it,
-- as the default sets of ProjectRole do; the other roles get it from an admin of the schemes.
UPDATE odt_access.permission_scheme
SET admin = array_append(admin, 'odt.issue.archive')
WHERE NOT ('odt.issue.archive' = ANY (admin));
