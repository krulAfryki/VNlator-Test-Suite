import com.vnlator.suite.OcrReader
import com.vnlator.suite.TextReader
import java.io.File

/** The suite's text reader, when TESTLAB_MODELS names the directory with its models. */
object LabReader {
    fun create(): TextReader? = System.getenv("TESTLAB_MODELS")?.let { OcrReader(File(it)) }
}
