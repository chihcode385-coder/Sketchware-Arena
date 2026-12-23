// JVM-only Android-shaped test doubles. These do not emulate Android or a document picker.
package fixture

class Bundle
class Uri(val value: String)
object Recording { val events = mutableListOf<String>() }
fun mark(label: String): String { Recording.events.add(label); return label }
abstract class ActivityResultContract<I, O> { abstract fun result(input: I): O }
class ActivityResultContracts {
    class OpenDocumentTree : ActivityResultContract<Uri?, Uri?>() {
        override fun result(input: Uri?) = input
    }
}
fun interface ActivityResultCallback<O> { fun onActivityResult(result: O) }
class ActivityResultLauncher<I>(private val callback: (I) -> Unit) {
    fun launch(input: I) { callback(input) }
}
open class Activity {
    init { Recording.events.add("base") }
    fun <I, O> registerForActivityResult(contract: ActivityResultContract<I, O>, callback: ActivityResultCallback<O>): ActivityResultLauncher<I> {
        Recording.events.add("register")
        return ActivityResultLauncher { input -> callback.onActivityResult(contract.result(input)) }
    }
    fun getApplicationContext(): Activity = this
    open fun onCreate(savedInstanceState: Bundle?) {}
}
object SketchwareUtil {
    fun showMessage(context: Activity, message: String) { Recording.events.add("toast:$message") }
}
object Toast {
    const val LENGTH_SHORT = 0
    fun makeText(context: Activity, message: String, duration: Int): Message = Message(message)
    class Message(private val value: String) {
        fun show() { Recording.events.add("toast:$value") }
    }
}
fun main() {
    val activity = MainActivity()
    check(Recording.events == listOf("base", "first", "register")) { "construction order/lazy timing changed: ${Recording.events}" }
    check(activity.captionForTest() == "Folder Folder init") { "template/call/argument alias changed" }
    activity._setupButtons()
    check(activity._echo("ok") == "Folder ok")
    activity.launchForTest(null)
    check(Recording.events.last() == "toast:لم يتم اختيار مجلد") { "nullable callback/Arabic string changed" }
    activity.launchForTest(Uri("selected"))
    check(activity.selectedForTest()?.value == "selected") { "non-null callback body lost" }
    check(activity.lazyForTest() == "lazy" && Recording.events.last() == "lazy") { "delegate initialized eagerly" }
    println("PASS compiled generated Kotlin: callback null/non-null, inferred launcher type, initializer order, lazy timing, empty function and parameter templates")
}
