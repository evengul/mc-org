-- MCO-737: "Not yet" on the Ready to mark done offer survives a reload.
--
-- What is stored is a signature of the facts the offer was made on (task count, ticked tasks, the
-- newest task, gathering required and collected), not a flag. The offer is hidden only while the
-- signature still matches, so a new task or a changed quantity brings it back without every writer
-- of tasks and progress having to remember to clear a column.
ALTER TABLE projects ADD COLUMN ready_dismissed_signature TEXT;
