-- MCO-311: the role that gates sharing a design with the community is a reviewer's role, not a
-- creator's. Anyone may create a design since MCO-291; this role approves other authors' designs
-- and shares its holder's own without review.
--
-- A user holding both active (nothing writes idea_reviewer before this, so only a hand INSERT could
-- make one) would trip the unique index on (user_id, role) WHERE is_active: the old row goes first.
DELETE FROM global_user_roles creator
WHERE creator.role = 'idea_creator'
  AND creator.is_active
  AND EXISTS (
      SELECT 1 FROM global_user_roles reviewer
      WHERE reviewer.user_id = creator.user_id AND reviewer.role = 'idea_reviewer' AND reviewer.is_active
  );

UPDATE global_user_roles
SET role = 'idea_reviewer', updated_at = CURRENT_TIMESTAMP
WHERE role = 'idea_creator';
