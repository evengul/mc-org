-- MCO-774: a design shared with a world, beside PRIVATE / PUBLIC rather than a third visibility.
--
-- A share names its world, and a design can be shared with several, so it is a relation and not an
-- `ideas.visibility` value (see IdeaVisibility.kt). It grants reading and importing to whoever is a
-- member of the world *at read time*: nothing here copies membership, so a member who leaves loses
-- the design with the world, and one who joins gains it.
--
-- Both sides cascade. Deleting the world drops its shares; deleting the design (or its creator's
-- account, which deletes the design) drops them too. The creator leaving the world does not: the
-- share is the creator's to withdraw, and they can, member or not.

CREATE TABLE idea_shares (
    idea_id    INTEGER     NOT NULL REFERENCES ideas (id) ON DELETE CASCADE,
    world_id   INTEGER     NOT NULL REFERENCES world (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (idea_id, world_id)
);

-- The read below goes from the world side for "which designs does this world see".
CREATE INDEX idea_shares_world_idx ON idea_shares (world_id);

-- Whether a design is shared with a world [p_user_id] is a member of: the one statement of that
-- rule. IdeaVisibilityPlugin, the design listings and the project page each call it, so the join
-- cannot drift between them (IdeaAccess.kt). A NULL or unknown user is a member of nothing.
--
-- A banned player keeps their world_members row (world_role 1000, Role.BANNED), so membership is
-- `world_role <= 100` (Role.MEMBER), the same line WorldParticipantPlugin draws.
CREATE FUNCTION idea_shared_with(p_idea_id INTEGER, p_user_id INTEGER) RETURNS BOOLEAN
    LANGUAGE sql
    STABLE
AS
$$
SELECT EXISTS (SELECT 1
               FROM idea_shares s
                        JOIN world_members m ON m.world_id = s.world_id
               WHERE s.idea_id = p_idea_id
                 AND m.user_id = p_user_id
                 AND m.world_role <= 100)
$$;
