package com.newoether.agora.tool

import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.util.SHELL_FILE_EDIT_MAX_OPERATIONS
import com.newoether.agora.util.SHELL_FILE_GREP_MAX_CONTEXT_LINES
import com.newoether.agora.viewmodel.GenerationContext

private const val EXPECTED_SHA256_DESCRIPTION =
    "SHA-256 (hex) the file must have now; otherwise nothing is written."

private const val TAIL_LINES_DESCRIPTION =
    "Only the last N output lines. Can be combined with head_lines."

private const val HEAD_LINES_DESCRIPTION =
    "Only the first N output lines."

private const val SHELL_DESCRIPTION =
    "What this call does, in a few words."

internal object ShellToolDefinitions {
    private fun shellListDescription(
        allDeviceNames: List<String>,
        standardServerNames: List<String>,
    ): String {
        val base = "List configured shell servers. Available: ${allDeviceNames.joinToString(", ")}."
        return if (standardServerNames.isNotEmpty() && standardServerNames.size < allDeviceNames.size) {
            "$base Durable jobs, images, and transfer: ${standardServerNames.joinToString(", ")}."
        } else {
            base
        }
    }

    private fun serverPropertyDescription(names: List<String>): String =
        if (names.size == 1) {
            "Shell server name (optional; defaults to ${names.single()})."
        } else {
            "Always give this. Shell server name (see shell_list)."
        }

    fun build(ctx: GenerationContext): List<ToolDefinition> {
        if (!ctx.shellEnabled) return emptyList()
        val allDeviceNames = shellServerNames(ctx)
        if (allDeviceNames.isEmpty()) return emptyList()

        val standardServerNames = shellServerNames(ctx, standardOnly = true)
        val serverPropDesc = serverPropertyDescription(allDeviceNames)
        // Local Sandbox and Conch keep foreground execution durable when its wait budget expires.
        // timeout_ms is required so the model chooses how long this observation should wait.
        val shellRequiredParams =
            if (allDeviceNames.size == 1) listOf("description", "command", "timeout_ms")
            else listOf("description", "command", "server", "timeout_ms")

        val standardServerDescription = if (standardServerNames.isEmpty()) "" else serverPropertyDescription(
            standardServerNames,
        )
        val shellTools = buildList {
            add(ToolDefinition(function = ToolFunction(
                name = "shell_list",
                description = shellListDescription(allDeviceNames, standardServerNames),
                parameters = ToolParameters(properties = mapOf("description" to ToolProperty("string", SHELL_DESCRIPTION)), required = listOf("description"))
            )))
            add(ToolDefinition(function = ToolFunction(
                name = "shell_exec",
                description = "Execute a shell command (keeps up to 1MB of output). On Local Sandbox and Conch it is a job that runs independently of this call, see shell_job_*. After app process death, unfinished Local Sandbox jobs are marked interrupted and never replayed.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "description" to ToolProperty("string", SHELL_DESCRIPTION),
                        "command" to ToolProperty("string", "Shell command to execute (max 64KB UTF-8)."),
                        "server" to ToolProperty("string", serverPropDesc),
                        "timeout_ms" to ToolProperty("integer", "How long to wait (max 295000ms). On Local Sandbox and Conch a command that takes longer goes on as the same durable job, never killed or restarted, and you get its job_id. With background=true: longest runtime, then it is killed (max 2h)."),
                        "workdir" to ToolProperty("string", "Optional working directory (max 32KB UTF-8)."),
                        "background" to ToolProperty("boolean", "Start a job on Local Sandbox or Conch and return its job_id immediately. Default false."),
                        "head_lines" to ToolProperty("integer", HEAD_LINES_DESCRIPTION),
                        "tail_lines" to ToolProperty("integer", TAIL_LINES_DESCRIPTION),
                    ),
                    required = shellRequiredParams
                )
            )))
            if (standardServerNames.isNotEmpty()) {
                val jobRequired = if (standardServerNames.size == 1) {
                    listOf("description")
                } else {
                    listOf("description", "server")
                }
                add(ToolDefinition(function = ToolFunction(
                    name = "shell_job_list",
                    description = "List retained shell jobs on Local Sandbox or Conch, including completed foreground commands. Paginate with next_offset while has_more is true.",
                    parameters = ToolParameters(
                        properties = mapOf(
                            "description" to ToolProperty("string", SHELL_DESCRIPTION),
                            "server" to ToolProperty("string", standardServerDescription),
                            "offset" to ToolProperty("integer", "Zero-based page offset (default 0)."),
                            "limit" to ToolProperty("integer", "Max jobs per page (default 10, max 100)."),
                        ),
                        required = jobRequired,
                    ),
                )))
                add(ToolDefinition(function = ToolFunction(
                    name = "shell_job_get",
                    description = "Get status and bounded output for a Local Sandbox or Conch shell job. Prefer shell_job_wait to block.",
                    parameters = ToolParameters(
                        properties = mapOf(
                            "head_lines" to ToolProperty("integer", HEAD_LINES_DESCRIPTION),
                            "tail_lines" to ToolProperty("integer", TAIL_LINES_DESCRIPTION),
                            "job_id" to ToolProperty("string", "Shell job id."),
                            "description" to ToolProperty("string", SHELL_DESCRIPTION),
                            "server" to ToolProperty("string", standardServerDescription),
                        ),
                        required = listOf("job_id") + jobRequired,
                    ),
                )))
                add(ToolDefinition(function = ToolFunction(
                    name = "shell_job_wait",
                    description = "Wait until a Local Sandbox or Conch shell job finishes, at most timeout_ms. Then returns the output so far and leaves the job running; call shell_job_wait again to keep waiting. Do that until it is done if you need its result, instead of ending your answer.",
                    parameters = ToolParameters(
                        properties = mapOf(
                            "job_id" to ToolProperty("string", "Shell job id."),
                            "timeout_ms" to ToolProperty("integer", "Required. Max ms to wait per call (clamped to ${ShellDurableJobExecutor.maxWaitMs(ctx)}ms)."),
                            "description" to ToolProperty("string", SHELL_DESCRIPTION),
                            "server" to ToolProperty("string", standardServerDescription),
                            "head_lines" to ToolProperty("integer", HEAD_LINES_DESCRIPTION),
                            "tail_lines" to ToolProperty("integer", TAIL_LINES_DESCRIPTION),
                        ),
                        required = listOf("job_id", "timeout_ms") + jobRequired,
                    ),
                )))
                add(ToolDefinition(function = ToolFunction(
                    name = "shell_job_stop",
                    description = "Stop a running Local Sandbox or Conch shell job and its process tree.",
                    parameters = ToolParameters(
                        properties = mapOf(
                            "job_id" to ToolProperty("string", "Shell job id."),
                            "description" to ToolProperty("string", SHELL_DESCRIPTION),
                            "server" to ToolProperty("string", standardServerDescription),
                        ),
                        required = listOf("job_id") + jobRequired,
                    ),
                )))
            }
        }

        val fileServerProperty = ToolProperty("string", serverPropDesc)
        val fileRequired = if (allDeviceNames.size == 1) emptyList<String>() else listOf("server")

        val fileTools = listOf(
            ToolDefinition(function = ToolFunction(
                name = "file_read",
                description = "Read a file on a shell server or Local Sandbox (memory_read is for NOIR memory). With start_line or max_lines: numbered lines. Otherwise a raw part by bytes. Long files come in parts; the result says where to go on. In large files, find the place with file_grep first.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "path" to ToolProperty("string", "Absolute file path."),
                        "server" to fileServerProperty,
                        "offset" to ToolProperty("integer", "Optional byte offset. In line mode, line 1 starts at this offset."),
                        "limit" to ToolProperty("integer", "Optional byte mode limit (default and max 1MB; 0 or null uses default)."),
                        "start_line" to ToolProperty("integer", "Optional line mode 1-based start line (0 or null unset)."),
                        "max_lines" to ToolProperty("integer", "Optional line mode max lines (default $FILE_READ_DEFAULT_LINES, max $FILE_READ_MAX_LINES; 0 or null unset).")
                    ),
                    required = listOf("path") + fileRequired
                )
            )),
            ToolDefinition(function = ToolFunction(
                name = "file_write",
                description = "Write a file, new or completely replaced. To change part of a file use file_edit. Returns the new sha256.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "path" to ToolProperty("string", "Absolute file path."),
                        "content" to ToolProperty("string", "UTF-8 content to write (max 1MB)."),
                        "server" to fileServerProperty,
                        "expected_sha256" to ToolProperty("string", EXPECTED_SHA256_DESCRIPTION),
                    ),
                    required = listOf("path", "content") + fileRequired
                )
            )),
            ToolDefinition(function = ToolFunction(
                name = "file_edit",
                description = "Replace old_string with new_string in a file (must match once unless replace_all is true). Use file_multi_edit for multiple edits. Returns the new sha256 and edited snippets.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "path" to ToolProperty("string", "Absolute file path."),
                        "old_string" to ToolProperty("string", "Exact text to match (LF and CRLF treated as equivalent)."),
                        "new_string" to ToolProperty("string", "Replacement text (may be empty to delete). Preserves matched/file line endings."),
                        "server" to fileServerProperty,
                        "replace_all" to ToolProperty("boolean", "Optional (default false): replace all occurrences."),
                        "expected_sha256" to ToolProperty("string", EXPECTED_SHA256_DESCRIPTION),
                    ),
                    required = listOf("path", "old_string", "new_string") + fileRequired
                )
            )),
            ToolDefinition(function = ToolFunction(
                name = "file_multi_edit",
                description = "Apply ordered replacements to one file atomically; each edit sees the prior result, and nothing is written if any fails.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "path" to ToolProperty("string", "Absolute file path."),
                        "server" to fileServerProperty,
                        "edits" to ToolProperty(
                            "array",
                            "1 to $SHELL_FILE_EDIT_MAX_OPERATIONS ordered replacements (LF/CRLF equivalent).",
                            items = ToolProperty(
                                "object",
                                "One replacement.",
                                properties = mapOf(
                                    "old_string" to ToolProperty("string", "Exact non-empty text to find."),
                                    "new_string" to ToolProperty("string", "Replacement text (may be empty)."),
                                    "replace_all" to ToolProperty("boolean", "Optional (default false): replace all occurrences."),
                                ),
                                required = listOf("old_string", "new_string"),
                            ),
                        ),
                        "expected_sha256" to ToolProperty("string", EXPECTED_SHA256_DESCRIPTION),
                    ),
                    required = listOf("path", "edits") + fileRequired
                )
            )),
            ToolDefinition(function = ToolFunction(
                name = "file_glob",
                description = "List up to 1000 files matching a glob pattern, skipping .git/.hg/.svn. Patterns without '/' match names at any depth; '**' crosses directories. Returns truncated flag.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "pattern" to ToolProperty("string", "Glob pattern (e.g. '*.go', '*.md')."),
                        "server" to fileServerProperty,
                        "path" to ToolProperty("string", "Optional base directory."),
                        "depth" to ToolProperty("integer", "Max directory depth below path: 1 = base only, 0 = unlimited; omit for server default.")
                    ),
                    required = listOf("pattern") + fileRequired
                )
            )),
            ToolDefinition(function = ToolFunction(
                name = "file_grep",
                description = "Search for up to 500 regex matches in files, skipping files over 500KB and .git/.hg/.svn. Returns skipped_large_files count and truncated flag.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "pattern" to ToolProperty("string", "Regular expression to search for."),
                        "server" to fileServerProperty,
                        "path" to ToolProperty("string", "Optional file or directory to search."),
                        "glob" to ToolProperty("string", "Optional glob filter for file names."),
                        "case_insensitive" to ToolProperty("boolean", "Optional (default false): case-insensitive match."),
                        "context" to ToolProperty("integer", "Optional context lines before and after each match (default 0, clamped to 0-$SHELL_FILE_GREP_MAX_CONTEXT_LINES).")
                    ),
                    required = listOf("pattern") + fileRequired
                )
            ))
        )

        val imageTools = if (standardServerNames.isEmpty()) {
            emptyList()
        } else {
            val imageRequired = if (standardServerNames.size == 1) {
                listOf("path")
            } else {
                listOf("path", "server")
            }
            listOf(
                ToolDefinition(
                    function = ToolFunction(
                        name = "file_view_image",
                        description =
                            "Load an image from Local Sandbox or Conch as visual context.",
                        parameters = ToolParameters(
                            properties = mapOf(
                                "path" to ToolProperty(
                                    "string",
                                    "Absolute image path.",
                                ),
                                "server" to ToolProperty("string", standardServerDescription),
                            ),
                            required = imageRequired,
                        ),
                    ),
                ),
            )
        }

        return (shellTools + fileTools + imageTools + fileTransferDefinition()).map(::serverFirst)
    }

    /**
     * Low Context Mode shell surface: shell_list, shell_exec and file_view_image with compact
     * descriptions. Durable-job management and the file_* family stay out of the small window;
     * shell_exec covers their reads and edits through ordinary commands.
     */
    fun buildMinimal(ctx: GenerationContext): List<ToolDefinition> {
        if (!ctx.shellEnabled) return emptyList()
        val allDeviceNames = shellServerNames(ctx)
        if (allDeviceNames.isEmpty()) return emptyList()
        val standardServerNames = shellServerNames(ctx, standardOnly = true)
        val serverPropDesc = serverPropertyDescription(allDeviceNames)
        val shellRequiredParams =
            if (allDeviceNames.size == 1) listOf("description", "command", "timeout_ms")
            else listOf("description", "command", "server", "timeout_ms")
        val tools = mutableListOf(
            ToolDefinition(function = ToolFunction(
                name = "shell_list",
                description = shellListDescription(allDeviceNames, standardServerNames),
                parameters = ToolParameters(
                    properties = mapOf("description" to ToolProperty("string", SHELL_DESCRIPTION)),
                    required = listOf("description"),
                ),
            )),
            ToolDefinition(function = ToolFunction(
                name = "shell_exec",
                description = "Execute a shell command and return bounded output. A command still running " +
                    "when the wait budget expires keeps running as a durable job; the result then carries its job_id.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "description" to ToolProperty("string", SHELL_DESCRIPTION),
                        "command" to ToolProperty("string", "Shell command to execute."),
                        "server" to ToolProperty("string", serverPropDesc),
                        "timeout_ms" to ToolProperty("integer", "Required. Foreground wait budget in ms."),
                        "workdir" to ToolProperty("string", "Optional working directory."),
                        "head_lines" to ToolProperty("integer", "Optional: return only the first N output lines."),
                        "tail_lines" to ToolProperty("integer", "Optional: return only the last N output lines."),
                    ),
                    required = shellRequiredParams,
                ),
            )),
        )
        if (standardServerNames.isNotEmpty()) {
            val standardServerDescription = serverPropertyDescription(standardServerNames)
            tools += ToolDefinition(function = ToolFunction(
                name = "file_view_image",
                description = "Load an image from Local Sandbox or Conch as visual context.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "path" to ToolProperty("string", "Absolute image path."),
                        "server" to ToolProperty("string", standardServerDescription),
                    ),
                    required = if (standardServerNames.size == 1) listOf("path") else listOf("path", "server"),
                ),
            ))
        }
        return tools.map(::serverFirst)
    }

    /** Models write the arguments in this order, and one that comes after a long text is easily forgotten. */
    private fun serverFirst(tool: ToolDefinition): ToolDefinition {
        val parameters = tool.function.parameters
        if ("server" !in parameters.required) return tool
        val server = parameters.properties.getValue("server")
        return tool.copy(function = tool.function.copy(parameters = parameters.copy(
            properties = linkedMapOf("server" to server) + (parameters.properties - "server"),
            required = listOf("server") + (parameters.required - "server"),
        )))
    }
}
