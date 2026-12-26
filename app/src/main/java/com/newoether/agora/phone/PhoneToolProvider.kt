package com.newoether.agora.phone

import android.graphics.Bitmap
import com.newoether.agora.model.RunEffectIdentity
import com.newoether.agora.model.ToolImageAttachment
import com.newoether.agora.tool.ToolExecutionResult
import com.newoether.agora.tool.ToolProvider
import com.newoether.agora.viewmodel.ConfirmationOutcome
import com.newoether.agora.viewmodel.GenerationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.*

/** Normal tool provider. The existing executor supplies the exact authorized batch identity. */
internal class PhoneToolProvider(
    private val lease: PhoneControlLease,
    private val settings: () -> PhoneUseSettings,
    private val accepts: (RunEffectIdentity) -> Boolean,
    private val title: suspend (String) -> String,
    private val checkEntry: suspend (String, Boolean) -> String?,
    private val locked: () -> Boolean,
    private val device: (String) -> PhoneDevice,
    private val ownPackage: String,
    private val launcher: () -> String?,
    private val persist: suspend (Bitmap) -> ToolImageAttachment,
    private val captured: suspend (suspend () -> Bitmap) -> Bitmap,
    private val showControl: suspend (String) -> Unit,
    private val action: (String, Int, Int, Int, Int, Long) -> Unit,
    private val status: suspend (String?) -> Unit,
    private val operating: suspend (suspend () -> ToolExecutionResult) -> ToolExecutionResult = { it() },
    private val releaseControl: suspend (Long) -> Boolean = { true },
    /** Asks the user to approve a new claim; a refusal and an unanswered card stay distinct. */
    private val approve: suspend (RunEffectIdentity, String) -> ConfirmationOutcome =
        { _, _ -> ConfirmationOutcome.ALLOWED },
    /** Waits until NOIR's own assistant panel no longer covers the app. */
    private val clearWay: suspend () -> Unit = {},
    /** An approval is open. Only the user may tap that, so nothing here touches the screen meanwhile. */
    private val approvalOpen: () -> Boolean = { false },
) : ToolProvider {
    private var executionMode = "accessibility"
    private val executing = AtomicBoolean(false)
    private var screen: Pair<Long, PhoneScreenSpace>? = null
    private var treePackage: String? = null
    private var tree: Triple<Long, Triple<Int, Int, Int>, List<PhoneNode>>? = null
    /** What [PHONE_EASY_TOOLS] listed last, by lease. */
    private var shown: Pair<Long, List<PhoneElement>>? = null
    override fun definitions(ctx: GenerationContext) = phoneDefinitions(ctx)
    override fun handles(name: String) = name in PHONE_TOOL_NAMES
    override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String =
        executeOneShotResult(name, arguments, ctx).text
    override suspend fun executeOneShotResult(name: String, arguments: String, ctx: GenerationContext): ToolExecutionResult {
        val identity = ctx.toolEffectIdentity ?: return failure("stale_identity")
        // Refusals precede parsing, readiness probes, app resolution and every other device effect.
        var decision = if (name == "phone_claim") lease.claimRefusal(identity) else lease.authorize(identity)
        if (name in PHONE_EASY_TOOLS && (decision as? PhoneControlLease.Decision.Refused)?.code in setOf("not_claimed", "lease_expired")) {
            // A mistake in the steps should not cost the user a question.
            try {
                val args = Json.parseToJsonElement(arguments.ifBlank { "{}" }) as? JsonObject ?: throw PhoneFailure("bad_arguments")
                if (name == "phone_do") PhoneStep.read(args["steps"])
            } catch (error: PhoneFailure) {
                return failure(error.code, error.message)
            } catch (error: IllegalArgumentException) {
                return failure("bad_arguments", error.message)
            }
            val claimed = executeOneShotResult("phone_claim", "{}", ctx)
            if (claimed.isError) return claimed
            decision = lease.authorize(identity)
        }
        if (decision is PhoneControlLease.Decision.Refused) return refused(decision)
        if (!accepts(identity)) return failure("stale_identity")
        if (definitions(ctx).none { it.function.name == name }) return failure("not_admitted")
        // Concurrent device operations fail at a bounded decision; no lock spans platform work.
        if (!executing.compareAndSet(false, true)) return failure("phone_busy")
        return run {
            executionMode = ctx.phoneMode
            var permit = (decision as? PhoneControlLease.Decision.Granted)?.permit
                ?: lease.held.value?.takeIf { name == "phone_claim" && it.owner == identity.owner() }
                    ?.let { PhoneControlLease.Permit(identity, it.epoch) }
            try {
                if (!accepts(identity)) throw PhoneFailure("stale_identity")
                permit?.let { fence(it) }
                if (name == "phone_claim") lease.claimRefusal(identity)?.let { return@run refused(it) }
                val config = settings()
                val settingsFailure = phoneSettingsFailure(config, ctx.phoneMode)
                val readinessFailure = settingsFailure ?: checkEntry(ctx.phoneMode, name == "phone_claim")
                if (readinessFailure != null) {
                    permit?.let { lease.releaseEpoch(it.epoch, readinessFailure) }
                    throw PhoneFailure(readinessFailure)
                }
                permit?.let { fence(it) }
                if (!accepts(identity)) throw PhoneFailure("stale_identity")
                if (name == "phone_claim") lease.claimRefusal(identity)?.let { return@run refused(it) }
                if (locked()) {
                    lease.releaseOwner(identity.owner(), "screen_locked")
                    throw PhoneFailure("screen_locked")
                }
                val args = Json.parseToJsonElement(arguments.ifBlank { "{}" }) as? JsonObject
                    ?: throw PhoneFailure("bad_arguments")
                if (name == "phone_claim") {
                    // Occupied is a pure lease decision. Do not start a service or alter windows.
                    val conversationTitle = title(identity.conversationId)
                    if (!accepts(identity)) throw PhoneFailure("stale_identity")
                    // A reclaim by the current holder needs no new approval.
                    if (permit == null && config.confirmClaim) {
                        when (approve(identity, conversationTitle)) {
                            ConfirmationOutcome.ALLOWED -> Unit
                            ConfirmationOutcome.DENIED -> throw PhoneFailure("claim_denied")
                            ConfirmationOutcome.TIMED_OUT -> throw PhoneFailure("claim_timeout")
                        }
                        if (!accepts(identity)) throw PhoneFailure("stale_identity")
                        lease.claimRefusal(identity)?.let { return@run refused(it) }
                        if (locked()) throw PhoneFailure("screen_locked")
                    }
                    when (val claim = lease.claim(identity, conversationTitle, ctx.phoneMode)) {
                        is PhoneControlLease.Decision.Refused -> return@run refused(claim)
                        is PhoneControlLease.Decision.Granted -> permit = claim.permit
                    }
                    fence(checkNotNull(permit))
                    try { showControl(ctx.phoneMode) } catch (error: Exception) {
                        val reason = when (error) {
                            is PhoneFailure -> error.code
                            is SecurityException -> "permission_lost:${ctx.phoneMode}_security_exception"
                            else -> "overlay_failed"
                        }
                        lease.releaseEpoch(checkNotNull(permit).epoch, reason)
                        throw error
                    }
                    fence(checkNotNull(permit))
                    return@run success(buildJsonObject { put("status", "claimed"); put("idle_seconds", 300) })
                }
                val authorized = checkNotNull(permit)
                fence(authorized)
                if (name == "phone_release") {
                    lease.release(authorized)?.let { throw PhoneFailure(it) }
                    val restored = releaseControl(authorized.epoch)
                    return@run if (restored) success(buildJsonObject { put("status", "released") })
                        else failure("screen_timeout_restore_failed")
                }
                status(name)
                val work: suspend () -> ToolExecutionResult = {
                    // Status pacing and visibility may suspend; revalidate before any device effect.
                    fence(authorized)
                    clearWay()
                    fence(authorized)
                    val backend = device(ctx.phoneMode)
                    checkApp(backend, authorized, withinOperation = name in ACTIONS)
                    val body = buildJsonObject {
                        put("status", "ok")
                        when (name) {
                            "phone_screenshot" -> Unit
                            in PHONE_EASY_TOOLS -> navigate(name, args, authorized, backend).forEach { (key, value) -> put(key, value) }
                            "phone_ui_tree" -> {
                                val dimensions = backend.dimensions()
                                val nodes = backend.nodes()
                                fence(authorized)
                                checkApp(backend, authorized, withinOperation = name in ACTIONS)
                                treePackage = backend.foreground()
                                tree = Triple(authorized.epoch, dimensions, nodes)
                                // Bounds use the latest screenshot's coordinates, the same space x/y input uses.
                                val space = screen?.takeIf { it.first == authorized.epoch }?.second?.takeIf {
                                    Triple(it.physicalWidth, it.physicalHeight, it.rotation) == dimensions
                                }
                                fun box(node: PhoneNode): List<Int> {
                                    val b = node.bounds
                                    if (space == null) return listOf(b.left, b.top, b.right, b.bottom)
                                    val (left, top) = space.screenshot(b.left, b.top)
                                    val (right, bottom) = space.screenshot(b.right, b.bottom)
                                    return listOf(left, top, right, bottom)
                                }
                                put("coordinates", if (space == null) "display" else "screenshot")
                                put("width", space?.screenshotWidth ?: dimensions.first)
                                put("height", space?.screenshotHeight ?: dimensions.second)
                                put("nodes", JsonArray(nodes.map { node -> buildJsonObject {
                                    put("index", node.index); put("text", node.text); put("role", node.role)
                                    put("bounds", JsonArray(box(node).map(::JsonPrimitive)))
                                    put("enabled", node.enabled); put("selected", node.selected)
                                    put("editable", node.editable); put("password", node.password)
                                } }))
                            }
                            "phone_tap", "phone_long_press" -> {
                                val (x, y) = point(args, authorized, backend)
                                val duration = if (name == "phone_tap") 60L else args.long("duration_ms", 800).coerceIn(500, 10_000)
                                fence(authorized); action(name, x, y, x, y, duration)
                                backend.tap(x, y, duration)
                            }
                            "phone_swipe" -> {
                                val (x, y) = point(args, authorized, backend)
                                val (endX, endY) = coordinates(args, "end_x", "end_y", authorized, backend)
                                val duration = args.long("duration_ms", 400).coerceIn(100, 10_000)
                                fence(authorized); action(name, x, y, endX, endY, duration)
                                backend.swipe(x, y, endX, endY, duration)
                            }
                            "phone_type" -> { fence(authorized); backend.type(args.string("text")) }
                            "phone_key" -> { fence(authorized); backend.key(args.string("key")) }
                            "phone_app_launch" -> {
                                val pkg = args.string("package")
                                if (!allowed(pkg)) throw PhoneFailure("app_blocked", pkg)
                                fence(authorized); backend.launch(pkg)
                            }
                            "phone_app_list" -> put("apps", JsonArray(backend.apps().filter { allowed(it.packageName) }.map {
                                buildJsonObject { put("package", it.packageName); put("label", it.label) }
                            }))
                            else -> throw PhoneFailure("unknown_tool")
                        }
                    }
                    fence(authorized)
                    val wantsScreenshot = name == "phone_screenshot" || ((name in ACTIONS || name in PHONE_EASY_TOOLS) && args["screenshot"]?.jsonPrimitive?.booleanOrNull == true)
                    val result = if (wantsScreenshot) {
                        if (name in ACTIONS) delay(180)
                        checkApp(backend, authorized, withinOperation = name in ACTIONS)
                        val picture = try {
                            captured {
                                // Leave capture-only hiding before any privacy fallback injects input.
                                checkApp(backend, authorized, withinOperation = name in ACTIONS, navigate = false)
                                backend.screenshot()
                            }
                        } catch (error: PhoneFailure) {
                            if (error.code == "app_blocked") {
                                checkApp(backend, authorized, withinOperation = name in ACTIONS)
                            }
                            throw error
                        }
                        val seen = if (isBlankScreen(picture)) body + ("note" to JsonPrimitive(BLANK_NOTE)) else body
                        val bitmap = shown?.second?.takeIf { name in PHONE_EASY_TOOLS }?.let { listed ->
                            val (width, height) = backend.dimensions()
                            markPhoneElements(picture, listed, width, height).also { if (it !== picture) picture.recycle() }
                        } ?: picture
                        try {
                            fence(authorized)
                            checkApp(backend, authorized, withinOperation = name in ACTIONS)
                            val dimensions = backend.dimensions()
                            val image = persist(bitmap)
                            fence(authorized)
                            screen = authorized.epoch to PhoneScreenSpace(checkNotNull(image.width), checkNotNull(image.height), dimensions.first, dimensions.second, dimensions.third)
                            ToolExecutionResult(JsonObject(seen + mapOf("width" to JsonPrimitive(image.width), "height" to JsonPrimitive(image.height))).toString(),
                                images = listOf(image), transcribeImages = true)
                        } finally { bitmap.recycle() }
                    } else success(body)
                    fence(authorized)
                    lease.complete(authorized)?.let { throw PhoneFailure(it) }
                    diagnostics(result)
                }
                if (name in ACTIONS) operating(work) else work()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                val code = when (error) {
                    is PhoneFailure -> error.code
                    is SecurityException -> "permission_lost:${ctx.phoneMode}_security_exception"
                    else -> null
                }
                if (code?.startsWith("permission_lost:") == true) {
                    permit?.let { lease.releaseEpoch(it.epoch, code) }
                }
                val fenced = permit?.let { lease.validate(it) }
                failure(fenced ?: code ?: "phone_failed", error.message, (error as? PhoneStepFailure)?.extra.orEmpty())
            } finally {
                try { status(null) } finally { executing.set(false) }
            }
        }
    }
    private suspend fun navigate(
        name: String,
        args: JsonObject,
        permit: PhoneControlLease.Permit,
        backend: PhoneDevice,
    ): Map<String, JsonElement> {
        val navigator = PhoneNavigator(backend, { fence(permit) }, { checkApp(backend, permit, withinOperation = name in ACTIONS) }, ::allowed,
            { kind, at, duration -> action(kind, at.left, at.top, at.right, at.bottom, duration) }, shown?.takeIf { it.first == permit.epoch }?.second.orEmpty())
        suspend fun look(settled: Boolean, find: String? = null) = navigator.look(settled).let {
            shown = permit.epoch to it.elements
            it.text(find)
        }
        if (name == "phone_look") {
            return mapOf("screen" to JsonPrimitive(look(settled = false, args["find"]?.jsonPrimitive?.contentOrNull)))
        }
        val steps = PhoneStep.read(args["steps"])
        val notes = mutableListOf<String>()
        steps.forEachIndexed { index, step ->
            try {
                navigator.run(step)?.let(notes::add)
            } catch (failed: PhoneFailure) {
                if (failed.code == "app_blocked") checkApp(backend, permit, withinOperation = true)
                fence(permit)
                val after = try { look(settled = true) } catch (unreadable: PhoneFailure) { null }
                throw PhoneStepFailure(failed, "Step ${index + 1} (${step.action} ${step.target}): ${failed.message}", buildMap {
                    put("done", JsonPrimitive(index))
                    if (after != null) put("screen", JsonPrimitive(after))
                })
            }
        }
        val after = look(settled = true)
        return buildMap {
            put("done", JsonPrimitive(steps.size))
            if (notes.isNotEmpty()) put("notes", JsonPrimitive(notes.joinToString(" ")))
            put("screen", JsonPrimitive(after))
        }
    }
    private fun fence(permit: PhoneControlLease.Permit) {
        lease.validate(permit)?.let { throw PhoneFailure(it) }
        if (!accepts(permit.identity)) throw PhoneFailure("stale_identity")
        if (approvalOpen()) throw PhoneFailure("approval_open", "NOIR is asking the user something. Try again once they answered.")
        phoneSettingsFailure(settings(), executionMode)?.let { reason ->
            lease.releaseEpoch(permit.epoch, reason)
            throw PhoneFailure(reason)
        }
    }
    private fun allowed(pkg: String): Boolean = settings().let {
        phoneAppAllowed(pkg, ownPackage, it.accessMode, it.packages, launcher())
    }
    private suspend fun checkApp(
        backend: PhoneDevice,
        permit: PhoneControlLease.Permit,
        withinOperation: Boolean,
        navigate: Boolean = true,
    ) {
        fence(permit)
        val pkg = backend.foreground()
        fence(permit)
        if (allowed(pkg)) return
        if (!navigate) throw PhoneFailure("app_blocked", pkg)
        val leaveBlockedApp: suspend () -> ToolExecutionResult = {
            // Read-only tools need no window change, but their privacy fallback injects UI input.
            fence(permit)
            backend.key("back")
            delay(150); fence(permit)
            if (!allowed(backend.foreground())) { fence(permit); backend.key("home") }
            throw PhoneFailure("app_blocked", pkg)
        }
        if (withinOperation) leaveBlockedApp() else operating(leaveBlockedApp)
    }
    private suspend fun point(args: JsonObject, permit: PhoneControlLease.Permit, backend: PhoneDevice): Pair<Int, Int> {
        val node = args["node"]?.jsonPrimitive?.intOrNull
        if (node == null) return coordinates(args, "x", "y", permit, backend)
        val snapshot = tree?.takeIf { it.first == permit.epoch && it.second == backend.dimensions() }
            ?: throw PhoneFailure("ui_tree_required")
        if (treePackage != backend.foreground()) throw PhoneFailure("ui_tree_required")
        val bounds = snapshot.third.getOrNull(node)?.bounds ?: throw PhoneFailure("invalid_node")
        return bounds.centerX() to bounds.centerY()
    }
    private fun coordinates(args: JsonObject, x: String, y: String, permit: PhoneControlLease.Permit, backend: PhoneDevice): Pair<Int, Int> {
        val space = screen?.takeIf { it.first == permit.epoch }?.second ?: throw PhoneFailure("screenshot_required")
        if (Triple(space.physicalWidth, space.physicalHeight, space.rotation) != backend.dimensions()) throw PhoneFailure("screen_changed")
        return space.physical(args[x]?.jsonPrimitive?.floatOrNull ?: throw PhoneFailure("bad_coordinates"),
            args[y]?.jsonPrimitive?.floatOrNull ?: throw PhoneFailure("bad_coordinates"))
    }
    private fun refused(value: PhoneControlLease.Decision.Refused) = failure(value.code,
        value.title?.let { "$it (${value.remainingMs} ms remaining)" })
    private fun failure(code: String, detail: String? = null, extra: Map<String, JsonElement> = emptyMap()) = ToolExecutionResult(buildJsonObject {
        put("error", code)
        put("message", code.replace('_', ' ') + detail?.takeIf { it != code && it.isNotBlank() }
            ?.let { ": ${it.take(1500)}" }.orEmpty())
        detail?.let { put("detail", it.take(1500)) }
        extra.forEach { (key, value) -> put(key, value) }
        lease.lastUnexpectedRelease()?.let { put("last_release", releaseJson(it)) }
    }.toString(), isError = true)
    private fun success(value: JsonObject) = diagnostics(ToolExecutionResult(value.toString()))
    private fun diagnostics(result: ToolExecutionResult): ToolExecutionResult {
        val release = lease.lastUnexpectedRelease() ?: return result
        val body = Json.parseToJsonElement(result.text).jsonObject
        return result.copy(text = JsonObject(body + ("last_release" to releaseJson(release))).toString())
    }
    private fun releaseJson(release: PhoneControlLease.Release) = buildJsonObject {
        put("reason", release.reason); put("epoch", release.epoch)
        put("held_ms", release.heldMs); put("mode", release.mode)
    }
    private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.content ?: throw PhoneFailure("bad_arguments", "$key is required")
    private fun JsonObject.long(key: String, default: Long) = this[key]?.jsonPrimitive?.longOrNull ?: default
    companion object {
        private const val BLANK_NOTE = "The picture is black. Control works. The app may still be starting, or it does not allow pictures of its screen. " +
            "Use phone_look to read it, or phone_do with open to open an app."
        private val ACTIONS = setOf("phone_do", "phone_tap", "phone_long_press", "phone_swipe", "phone_type", "phone_key", "phone_app_launch")
    }
}
