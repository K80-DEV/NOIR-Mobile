# Skills

Skills are reusable Markdown instruction files stored locally by NOIR.

When **Allow skill access** is enabled, each new generation freezes a compact catalog containing only skill file names and descriptions. The model can then use the skill tools to list, read, create, edit, or delete files. Skill bodies are never inserted into every request automatically; the model reads a relevant file on demand.

Give a long skill headings. Of one over 32 KB, the model first gets its beginning and the list of its headings, and then reads only the sections that it needs. NOIR Sync takes skills of up to 256 KB with a NOIR server from version 0.9.4.8.6 on, and up to 64 KB with an older one.

NOIR has no “active skill” file or active-skill toggle. Editing a skill affects later generations, while an already admitted generation keeps its frozen catalog and tool policy.

Skills are included in native exports and automatic backups. Import can merge them or replace the local skill database according to the selected import mode.
