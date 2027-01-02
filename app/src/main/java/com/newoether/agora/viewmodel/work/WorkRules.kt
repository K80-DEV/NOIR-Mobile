package com.newoether.agora.viewmodel.work

import kotlinx.serialization.json.Json

/**
 * What the checks on the work know about files, commands and their output. Nothing here knows the app or a tool.
 *
 * The idea, and much of what is looked for, comes from Modulator (Apache-2.0), see modulator-NOTICE.txt in the assets. The code is NOIR's own. The server
 * has the same rules in work_checks.py, and work_checks.json in the tests is the same file on both sides.
 */
internal object WorkRules {
    /** What kind of source a file is, by its ending. */
    private val KIND = listOf(
        "ts" to "ts tsx mts cts", "js" to "js jsx mjs cjs vue svelte", "py" to "py pyi", "go" to "go", "rust" to "rs",
        "jvm" to "java kt kts scala groovy", "ex" to "ex exs", "c" to "c h cc cpp cxx hpp m mm", "net" to "cs fs vb", "swift" to "swift",
        "dart" to "dart", "php" to "php", "ruby" to "rb", "sh" to "sh bash",
    ).flatMap { (kind, ends) -> ends.split(' ').map { it to kind } }.toMap()
    val NAME = mapOf(
        "ts" to "TypeScript", "js" to "JavaScript", "py" to "Python", "go" to "Go", "rust" to "Rust", "jvm" to "Java/Kotlin", "ex" to "Elixir",
        "c" to "C/C++", "net" to ".NET", "swift" to "Swift", "dart" to "Dart", "php" to "PHP", "ruby" to "Ruby", "sh" to "Shell",
    )
    val HOW = mapOf(
        "ts" to "the typecheck of the project (for example npx tsc --noEmit); tests can pass without checking types",
        "js" to "the tests or the linter of the project, or node --check",
        "py" to "the tests that cover it (for example pytest tests/test_x.py), or the program itself",
        "go" to "go vet ./... and the tests of the packages you changed", "rust" to "cargo check, and the tests that cover it",
        "jvm" to "the build or the tests of the module you changed", "ex" to "mix compile --warnings-as-errors, or the tests that cover it",
        "sh" to "bash -n, or the script itself if that is safe",
    )

    /** Not the user's source, or only for a moment. */
    val SKIP = Regex("(?:^|/)(?:node_modules|vendor|\\.venv|venv|site-packages|dist|build|target|deps|_build|\\.git)/|^/tmp/|^/var/tmp/")

    private class Check(val what: String, val kinds: List<String>, begins: String) { val begins = Regex("^(?:$begins)(?=\\s|$)") }

    /** What it checks, which sources, and how the command begins. */
    private val CHECKS = listOf(
        Check("types", listOf("ts", "js"), "(?:vue-)?tsc|svelte-check|(?:npm|pnpm|yarn|bun)(?: run)? (?:type-?check|check-?types|types|tsc|build|check)\\S*|deno check"),
        Check("test", listOf("ts", "js"), "(?:npm|pnpm|yarn|bun)(?: run)? (?:t|test\\S*)|vitest|jest|mocha|ava|playwright test|cypress run|node (?:\\S+ )*--test\\S*|deno test"),
        Check("static", listOf("ts", "js"), "eslint|biome (?:check|lint|ci)|oxlint|node (?:--check|-c)|(?:npm|pnpm|yarn|bun)(?: run)? lint\\S*|deno lint"),
        Check("test", listOf("py"), "pytest|py\\.test|unittest|tox|nox|python\\S* \\S*test\\S*\\.py|\\S*/?manage\\.py test"),
        Check("static", listOf("py"), "mypy|pyright|basedpyright|ruff check|flake8|pylint|py_compile|compileall"),
        Check("test", listOf("go"), "go test"), Check("static", listOf("go"), "go (?:vet|build|install)|golangci-lint run|staticcheck"),
        Check("test", listOf("rust"), "cargo (?:\\+\\S+ )?(?:test|nextest run)"),
        Check("static", listOf("rust"), "cargo (?:\\+\\S+ )?(?:check|build|clippy)|rustc"),
        Check("test", listOf("jvm"), "(?:\\S*/)?(?:gradlew?|mvnw?)(?:\\.bat)? (?:.*\\s)?(?:\\S*[tT]est\\S*|check|verify)"),
        Check("static", listOf("jvm"), "(?:\\S*/)?(?:gradlew?|mvnw?)(?:\\.bat)? (?:.*\\s)?(?:\\S*(?:assemble|[cC]ompile|[bB]uild|lint|package|install)\\S*)|javac|kotlinc"),
        Check("test", listOf("ex"), "mix test"), Check("static", listOf("ex"), "mix (?:compile|dialyzer|credo)"),
        Check("test", listOf("net"), "dotnet test"), Check("static", listOf("net"), "dotnet build"),
        Check("test", listOf("swift"), "swift test|xcodebuild .*test"), Check("static", listOf("swift"), "swift build|xcodebuild"),
        Check("test", listOf("dart"), "(?:flutter|dart) test"), Check("static", listOf("dart"), "(?:flutter|dart) analyze"),
        Check("test", listOf("php"), "\\S*phpunit|\\S*pest|composer test"), Check("static", listOf("php"), "php -l|\\S*phpstan"),
        Check("test", listOf("ruby"), "rspec|rake test|rails test"), Check("static", listOf("ruby"), "ruby -c|rubocop"),
        Check("static", listOf("sh"), "(?:bash|sh) -n|shellcheck"),
        Check("static", listOf("c"), "gcc|g\\+\\+|cc|clang(?:\\+\\+)?|cmake --build|ninja"), Check("test", listOf("c"), "ctest"),
        Check("test", emptyList(), "make (?:\\S+ )*(?:test|check)\\S*|just test\\S*"), Check("static", emptyList(), "make|just \\S+|pre-commit run"),
        Check("run", listOf("py"), "python\\S* (?!-)\\S+"), Check("run", listOf("js", "ts"), "(?:node|tsx|ts-node|deno run|bun run|bun) (?!-)\\S+"),
        Check("run", listOf("sh"), "(?:bash|sh|zsh) (?!-)\\S+"), Check("run", listOf("ruby"), "ruby (?!-)\\S+"),
        Check("run", listOf("php"), "php (?!-)\\S+"), Check("run", emptyList(), "(?:\\./|/)\\S+"),
    )

    /** What stands before the command that counts. */
    private val BEFORE = Regex(
        "^(?:[A-Za-z_]\\w*=\\S*|env|time|nice|command|exec|sudo|npx(?: --yes| -y| --no-install)*|bunx|pnpm (?:exec|dlx)|yarn exec" +
            "|timeout(?: -\\S+)* \\S+|(?:uv|poetry|pdm|pipenv|hatch|rye) run|bundle exec|python[\\d.]* -m)\\s+",
    )
    private val PASSED = lines("\\b[1-9]\\d* (?:passed|passing)\\b|^OK\\b|# fail 0\\b|^test result: ok|BUILD SUCCESSFUL|^ok\\s+\\S")
    private val FAILED = lines("\\b[1-9]\\d* (?:failed|failing|errors?)\\b|^FAILED\\b|^--- FAIL|^FAIL\\b|error TS\\d+|^error(?:\\[E\\d+\\])?:|^not ok\\b|BUILD FAILED|# fail [1-9]")
    private val NO_TESTS = Regex("no tests ran|collected 0 items|No tests found|no test files|# tests 0\\b", RegexOption.IGNORE_CASE)

    class Sign(val rule: String, sign: String, val tell: String) { val sign = lines(sign) }

    /** What the output of a command says, and what the AI is told about it. */
    val SIGNS = listOf(
        Sign("no-tests", "no tests ran|collected 0 items|No tests found", "No test ran, so this checked nothing. Look at the path and the filter, and run the tests you mean."),
        Sign("go-modules", "updates to go\\.mod needed|missing go\\.sum entry", "Go wants to change its module files. See what go mod tidy -diff would do before you change go.mod or go.sum."),
        Sign("cargo-lock", "lock file .* needs to be updated but --locked", "Cargo would change the lock file. Find out which change asks for that, and leave all other versions as they are."),
        Sign("mix-lock", "the dependency (?:does not match|is not available)|lock mismatch", "A dependency does not match mix.lock. Restore the locked version instead of upgrading."),
        Sign("esm-ending", "ERR_MODULE_NOT_FOUND[\\s\\S]{0,400}?\\.(?:js|mjs|ts)\\b|Relative import paths need explicit file extensions", "An import between files needs the ending that exists at run time, such as .js. Correct the import, not the module settings."),
        Sign("push-rejected", "^ ! \\[(?:remote )?rejected\\]|\\(non-fast-forward\\)", "The remote has work that is not here. Fetch and look at it first. Do not force the push unless the user said so."),
        Sign("unmerged", "^(?:UU|AA|DU|UD) |^CONFLICT \\(", "There are merge conflicts. Look at both sides before you choose, and keep what each of them was for."),
    )
    private val STRONG = Regex(
        "claude-(?:opus|sonnet|fable|mythos)|gpt-(?:5|6)(?!.*(?:mini|nano|luna))|\\bo[34](?!\\w)|gemini-(?:2\\.5-pro|3\\S*-pro|pro-latest|\\S*(?:argon|carbon|neon))",
        RegexOption.IGNORE_CASE,
    )
    val TEST_FILE = Regex("\\.(?:test|spec)\\.|(?:^|/)(?:tests?|__tests__|e2e|cypress)/", RegexOption.IGNORE_CASE)
    const val ONLY = "a test that keeps all others from running (.only)"
    val MARKS = listOf(
        "a merge conflict marker" to lines("^(?:<{7} |>{7} )"),
        ONLY to Regex("\\b(?:it|test|describe|context)\\.only\\(|\\b(?:fit|fdescribe)\\("),
    )
    val LOOSE = Regex("@ts-(?:ignore|nocheck)|\\bas any\\b|\\bas unknown as\\b")
    private val ERROR_LINE = Regex("\\b(?:error|failed|failure|exception|panic(?:ked)?|fatal|traceback|assert\\w*error|cannot|undefined reference)\\b", RegexOption.IGNORE_CASE)
    private val NO_ERROR = Regex("\\b(?:0|no) (?:errors?|failed|failures)\\b", RegexOption.IGNORE_CASE)
    private val WIDE = Regex("/|~/?|/home/?|/root/?|\\.\\.(?:/\\.\\.)*/?")

    private fun lines(pattern: String) = Regex(pattern, RegexOption.MULTILINE)

    fun strong(model: String) = STRONG.containsMatchIn(model)
    fun wide(path: String) = WIDE.matches(path.trim())

    /** Only * and ? mean something. */
    fun like(pattern: String, text: String): Boolean = Regex(
        pattern.map { if (it == '*') ".*" else if (it == '?') "." else Regex.escape(it.toString()) }.joinToString(""), RegexOption.DOT_MATCHES_ALL,
    ).matches(text)

    /** A pattern for files also fits at the end of a path. */
    fun fileLike(pattern: String, path: String): Boolean = pattern.replace("**", "*").let { like(it, path) || like("*/$it", path) }

    /** ts, py and so on, or null for what needs no check. */
    fun source(path: String): String? {
        val name = path.substringAfterLast('/')
        return if (SKIP.containsMatchIn(path) || '.' !in name) null else KIND[name.substringAfterLast('.').lowercase()]
    }

    private val HEREDOC = Regex("(?<!<)<<-?\\s*(['\"]?)([A-Za-z_]\\w*)\\1")

    /** The command without the texts that it only passes on. */
    private fun withoutHeredocs(command: String): String {
        val out = ArrayList<String>()
        val until = ArrayDeque<String>()
        for (line in command.split('\n')) {
            if (until.isNotEmpty()) {
                if (line.trim() == until.first()) until.removeFirst()
                continue
            }
            out += line
            HEREDOC.findAll(line).forEach { until += it.groupValues[2] }
        }
        return out.joinToString("\n")
    }

    /** One command, and what comes after it: "", "&&", "||", "|", ";" or "&". */
    data class Piece(val text: String, val after: String)

    fun pieces(command: String): List<Piece> {
        val text = withoutHeredocs(command).replace("\\\n", " ")
        val out = ArrayList<Piece>()
        val piece = StringBuilder()
        var quote: Char? = null
        var at = 0
        fun end(after: String, length: Int) { out += Piece(piece.toString(), after); piece.clear(); at += length }
        while (at < text.length) {
            val c = text[at]
            val two = text.substring(at, minOf(at + 2, text.length))
            when {
                c == '\\' && quote != '\'' -> { piece.append(two); at += 2 }
                quote != null -> { if (c == quote) quote = null; piece.append(c); at++ }
                c == '\'' || c == '"' || c == '`' -> { quote = c; piece.append(c); at++ }
                two == "&&" || two == "||" -> end(two, 2)
                two == "|&" -> end("|", 2)
                c == '|' || c == ';' || c == '\n' || c == '&' && piece.lastOrNull() != '>' && text.getOrNull(at + 1) != '>' ->
                    end(if (c == '\n') ";" else c.toString(), 1)
                else -> { piece.append(c); at++ }
            }
        }
        out += Piece(piece.toString(), "")
        return out.map { it.copy(text = it.text.trim().trim('(', ')', ' ')) }.filter { it.text.isNotEmpty() }
    }

    private val SPACE = Regex("\\s+")
    private val QUIET = Regex("\\s*\\d?>&?\\s*(?:\\d|/dev/null)(?=\\s|$)")

    /** The command that counts, without what stands before it: "FOO=1 timeout 60 uv run python -m pytest -q" is "pytest -q". */
    fun plain(piece: String): String {
        var text = QUIET.replace(piece.trim().replace(SPACE, " "), "")
        while (true) text = text.substring((BEFORE.find(text) ?: return text).range.last + 1)
    }

    private val WRITES_TO = Regex("(?<![<>&\\d=-])>>?\\s*([^\\s<>&|;]+)")
    private val QUOTED = Regex("'[^'\\n]*'(?=\\s*[^\\s>])")
    private val STREAM_EDIT = Regex("^(?:sed|perl)\\s")
    private val IN_PLACE = Regex("\\s(?:-\\w*i\\S*|--in-place\\S*)(?=\\s|$)")

    /** The source files that a command writes by itself, past the tools that are there for it. */
    fun written(command: String): List<String> = pieces(command).flatMap { (piece, _) ->
        val plain = plain(piece)
        val names = WRITES_TO.findAll(QUOTED.replace(piece, "''")).map { it.groupValues[1].trim('\'', '"') }.toMutableList()
        if (STREAM_EDIT.containsMatchIn(plain) && IN_PLACE.containsMatchIn(plain)) names += plain.split(' ').drop(2).map { it.trim('\'', '"') }
        else if (plain.startsWith("tee ")) names += plain.split(' ').drop(1).filter { !it.startsWith("-") }.map { it.trim('\'', '"') }
        names.filter { name -> source(name) != null && name.none { it in "$*(){}" } }
    }.distinct()

    /** What one check in a command says. [passed] is null where that cannot be said. */
    data class Ran(val what: String, val kinds: List<String>, val command: String, val passed: Boolean?)

    private val STOPPED = setOf(124, 126, 127, 137)
    private val ONLY_SHOWS = Regex("^(?:tail|head|tee|cat|grep|egrep|sed|less)\\b")

    fun ran(command: String, code: Int?, text: String): List<Ran> {
        val pieces = pieces(command)
        val checks = pieces.mapIndexedNotNull { at, piece ->
            val plain = plain(piece.text)
            CHECKS.firstOrNull { it.begins.containsMatchIn(plain) }?.let { Triple(at, it, plain) }
        }
        return checks.map { (at, check, plain) ->
            var said: Boolean? = null
            val rest = pieces.subList(at, pieces.size - 1)
            // It runs in the background, it did not begin, or it was stopped.
            if (code == null || code in STOPPED) Unit
            else if (rest.all { it.after == "&&" }) {
                // Everything after it ran only because it passed.
                val before = pieces.subList(0, at).all { it.after == "&&" }
                said = if (code == 0) true else if (before && checks.size == 1 && at == pieces.size - 1) false else null
            } else if (pieces[at].after == "|") {
                var last = at + 1
                while (last < pieces.size && pieces[last - 1].after == "|") last++
                if (pieces.subList(at + 1, last).all { ONLY_SHOWS.containsMatchIn(it.text) }) {
                    said = if (FAILED.containsMatchIn(text)) false else if (check.what == "test" && PASSED.containsMatchIn(text)) true else null
                }
            }
            if (said == null && code != null && code !in STOPPED && checks.size == 1 && FAILED.containsMatchIn(text)) said = false
            if (check.what == "test" && (NO_TESTS.containsMatchIn(text) || code == 5 && plain.startsWith("pytest")) && !PASSED.containsMatchIn(text)) said = null
            Ran(check.what, check.kinds, plain, said)
        }
    }

    /** Lines that name an error, from the middle of an output that the AI does not get to see. */
    fun errors(text: String, most: Int = 12): List<String> = text.lineSequence()
        .filter { ERROR_LINE.containsMatchIn(it) && !NO_ERROR.containsMatchIn(it) }.map { it.trim().take(300) }.distinct().take(most).toList()

    private val LANGUAGE = mapOf("py" to "py", "js" to "js", "mjs" to "js", "cjs" to "js", "ts" to "js", "mts" to "js", "cts" to "js", "go" to "go", "rs" to "rust")
    private val RUST_CHAR = Regex("'(?:\\\\[^\\n]{1,10}?|[^\\\\'\\n])'")
    private val BEFORE_PATTERN = Regex("(?:^|[(,=:\\[!&|?{};+\\n]|\\breturn|\\btypeof|=>)\\s*$")
    private val JS_PATTERN = Regex("/(?:\\\\[^\\n]|\\[(?:\\\\[^\\n]|[^\\]\\\\\\n])*\\]|[^/\\\\\\[\\n])+/")
    private val PY_BLOCK = Regex("^(?:async |def |class |if |elif |else|for |while |try|except|finally|with )")

    /** Why a file that was just written looks as if its end is missing, or null. When in doubt, null. */
    fun cutOff(path: String, text: String): String? {
        val end = path.substringAfterLast('.').lowercase()
        if (text.length > 262_144 || text.isBlank()) return null
        if (end == "json") {
            // Comments and a comma too many are usual in settings of programs. Only an end that is missing counts.
            if (runCatching { Json.parseToJsonElement(text.trimStart('\uFEFF')) }.isSuccess) return null
            return if (text.count { it == '{' || it == '[' } > text.count { it == '}' || it == ']' }) "it ends too early" else null
        }
        val kind = LANGUAGE[end] ?: return null
        val opened = ArrayDeque<Pair<Char, Int>>()
        var at = 0
        var line = 1
        val size = text.length
        fun passes(to: Int, length: Int) { for (i in at until minOf(to, size)) if (text[i] == '\n') line++; at = to + length }
        while (at < size) {
            val c = text[at]
            when {
                c == '\n' -> { line++; at++ }
                kind == "py" && c == '#' || kind != "py" && text.startsWith("//", at) -> at = text.indexOf('\n', at).let { if (it < 0) size else it }
                kind != "py" && text.startsWith("/*", at) -> {
                    val to = text.indexOf("*/", at + 2)
                    if (to < 0) return "the comment from line $line never ends"
                    passes(to, 2)
                }
                kind == "py" && (text.startsWith("\"\"\"", at) || text.startsWith("'''", at)) || c == '`' && kind in setOf("js", "go") -> {
                    val mark = if (kind == "py") text.substring(at, at + 3) else c.toString()
                    var to = at + mark.length
                    while (to < size && !text.startsWith(mark, to)) {
                        if (kind == "js" && text.startsWith("\${", to)) return null // code inside a text: too much for a quick look
                        to += if (text[to] == '\\' && kind != "go") 2 else 1
                    }
                    if (to >= size) return "the text from line $line never ends"
                    passes(to, mark.length)
                }
                c == '\'' && kind == "rust" -> at = RUST_CHAR.matchAt(text, at)?.let { it.range.last + 1 } ?: (at + 1)
                c == '\'' || c == '"' -> {
                    if (kind == "rust" && at > 0 && text[at - 1] in "r#") return null
                    var to = at + 1
                    while (to < size && text[to] != c && (text[to] != '\n' || kind == "rust")) to += if (text[to] == '\\') 2 else 1
                    if (to >= size) return "the text from line $line never ends"
                    if (text[to] == '\n') return null // this is not what it looks like
                    passes(to, 1)
                }
                kind == "js" && c == '/' && BEFORE_PATTERN.containsMatchIn(text.substring(maxOf(0, at - 40), at)) ->
                    at = (JS_PATTERN.matchAt(text, at) ?: return null).range.last + 1
                else -> {
                    if (c in "([{") opened.addLast(c to line)
                    else if (c in ")]}" && opened.removeLastOrNull()?.first != "([{"[")]}".indexOf(c)]) return null
                    at++
                }
            }
        }
        opened.lastOrNull()?.let { (c, from) -> return "the $c from line $from is never closed" }
        val last = text.trimEnd().substringAfterLast('\n').trim()
        return if (kind == "py" && last.endsWith(":") && PY_BLOCK.containsMatchIn(last)) "the block that begins in the last line is empty" else null
    }

    private val ONLY_A_HEADING = Regex("\\s*(?:#+ .*|\\*\\*[^*\\n]+\\*\\*|[-*_]{3,})\\s*")

    /** The paragraphs of [text] for which [known] is false. A block of code is one paragraph. */
    fun onlyNew(text: String, known: (String) -> Boolean): String {
        val parts = ArrayList<String>()
        val now = ArrayList<String>()
        var code = false
        fun end() { if (now.isNotEmpty()) parts += now.joinToString("\n"); now.clear() }
        for (line in text.trim().lines()) {
            if (line.trimStart().startsWith("```")) code = !code
            if (line.isNotBlank() || code) now += line else end()
        }
        end()
        val new = parts.filterTo(ArrayList()) { it.isNotBlank() && !known(it) }
        // A heading or "Here is the summary:" without what came after it is nothing.
        while (new.isNotEmpty() && (new.last().trimEnd().let { it.endsWith(":") || it.endsWith("\uff1a") } || ONLY_A_HEADING.matches(new.last()))) new.removeAt(new.size - 1)
        return new.joinToString("\n\n")
    }
}
