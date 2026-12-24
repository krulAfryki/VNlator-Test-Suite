import com.winlator.cmod.testlab.OcrReader
import com.winlator.cmod.testlab.TextReader
import java.io.File

/** The app's text reader, when TESTLAB_MODELS names the directory with its models. */
object LabReader {
    fun create(): TextReader? = System.getenv("TESTLAB_MODELS")?.let { OcrReader(File(it)) }
}
