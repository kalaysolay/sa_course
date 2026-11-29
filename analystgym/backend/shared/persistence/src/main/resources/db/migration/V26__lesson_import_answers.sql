CREATE TABLE lesson_draft_answers (
    lesson_id uuid PRIMARY KEY REFERENCES lesson_program_entries(id) ON DELETE CASCADE,
    markdown text NOT NULL CHECK (length(markdown) > 0)
);
