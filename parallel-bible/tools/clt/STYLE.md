# CLT — Claude's Literal Translation

A fresh English translation made by Claude (Anthropic's AI) directly from the original-language texts:
- New Testament: the SBL Greek New Testament (CC BY 4.0), as bundled in the app (`sblgnt.txt`).
- Old Testament: the Westminster Leningrad Codex (public domain), as bundled (`wlc.txt`).

Aim: accuracy first, then readability. It is literal-leaning, not word-for-word gibberish.

Rules:
- Translate the source text as bundled. A verse the source does not have is left out (the app shows a dash), e.g. Matt 17:21, Acts 8:37. Words the SBLGNT prints in [brackets] are translated in brackets.
- Keep the source's meaning, sentence structure and emphasis where English allows. Don't smooth over hard or ambiguous wording, and don't explain it either.
- Same Greek/Hebrew word → same English word where the sense is the same (e.g. δικαιοσύνη "righteousness", σάρξ "flesh", πίστις "faith", κόσμος "world", ψυχή "soul/life" as context requires).
- Keep "and" chains and "behold" (ἰδού → "look") moderately; keep Semitic idioms if they're understandable ("answered and said").
- Χριστός → "Christ" (or "the Christ" where the article marks the title); κύριος → "Lord"/"lord"/"master" by context.
- Modern English pronouns; no thee/thou.
- Own wording, made from the source text. Do not copy phrasing from copyrighted translations.
- One verse per line, KJV numbering: `book chapter verse<TAB>text`.
- Romans: the SBLGNT data has 16:24 (the grace benediction) and leaves out the doxology (KJV 16:25-27), so CLT does the same; the app shows a dash for 16:25-27. πίστις Ἰησοῦ Χριστοῦ is kept as "faith of Jesus Christ" (3:22, 3:26) to leave the genitive open, as the Greek does.

Old Testament (from the WLC):
- יהוה → "Yahweh" (pending the person's choice; if they pick "the LORD", replace throughout). אֱלֹהִים → "God" (or "gods" by context); אֲדֹנָי → "Lord"; יהוה צְבָאוֹת → "Yahweh of hosts"; אֵל שַׁדַּי → "God Almighty".
- הִנֵּה → "look" (as ἰδού in the NT). נֶפֶשׁ → "soul"/"life"/"person" by context; רוּחַ → "Spirit"/"spirit"/"wind"/"breath" by context; חֶסֶד → "steadfast love"; שְׁאוֹל → "Sheol".
- Keep "and" at the start of narrative clauses moderately; keep Hebrew idioms that are clear in English ("lifted up his eyes", "found favor in the eyes of").
- Names in their common English forms (Eve, Noah, Isaac, Jacob).
- WLC verse numbers are already shifted to the English numbering in wlc.txt; follow them.
- Psalms: the superscription is part of verse 1 ("For the director. A psalm of David."). Keep "Selah". Ecclesiastes: קֹהֶלֶת → "Qoheleth", הֶבֶל → "vapor".
- Prophets: the oracles themselves are not put in quotation marks (they are the book's own voice, often switching between the prophet and God). Quote only speech reported inside them ("Come, let us go up…", "Thus says Yahweh" inside narrative such as Isa 36–39, Jer narratives).
- Ketiv/qere: follow the qere.
