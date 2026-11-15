package tiiehenry.android.snapshot.provider.service.handler
// 验收：AS-48.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

/** JVM stand-ins for AppOpsManager.getOpsForPackage. The third argument is null when every op is requested. */
class OpsIntArrayOnly {
    var opsArgument: IntArray? = intArrayOf(1)

    fun getOpsForPackage(uid: Int, packageName: String, ops: IntArray?): List<String> {
        opsArgument = ops
        return listOf("int-array")
    }
}

class OpsBothOverloads {
    var used: String? = null

    fun getOpsForPackage(uid: Int, packageName: String, ops: Array<String>?): List<String> {
        used = "string"
        return listOf("string-array")
    }

    fun getOpsForPackage(uid: Int, packageName: String, ops: IntArray?): List<String> {
        used = "int"
        return listOf("int-array")
    }
}

class OpsNeither {
    fun unrelated(): Int = 0
}

class GetOpsForPackageMethodTest {

    @Test fun `int array overload is selected and invoked with null`() {
        val target = OpsIntArrayOnly()
        val method = getOpsForPackageMethod(OpsIntArrayOnly::class.java)
        assertEquals(Integer.TYPE, method.parameterTypes[0])
        assertEquals(String::class.java, method.parameterTypes[1])
        assertEquals(IntArray::class.java, method.parameterTypes[2])
        val result = method.invoke(target, 7, "com.example.app", null)
        assertEquals(listOf("int-array"), result)
        assertNull(target.opsArgument)
        assertSame(method, getOpsForPackageMethod(OpsIntArrayOnly::class.java))
    }

    @Test fun `string array overload is preferred when both exist`() {
        val target = OpsBothOverloads()
        val method = getOpsForPackageMethod(OpsBothOverloads::class.java)
        assertEquals(Array<String>::class.java, method.parameterTypes[2])
        val result = method.invoke(target, 7, "com.example.app", null)
        assertEquals(listOf("string-array"), result)
        assertEquals("string", target.used)
        assertSame(method, getOpsForPackageMethod(OpsBothOverloads::class.java))
    }

    @Test fun `missing overloads throw instead of returning null`() {
        val thrown = assertThrows(NoSuchMethodException::class.java) {
            getOpsForPackageMethod(OpsNeither::class.java)
        }
        assertEquals(NoSuchMethodException::class.java, thrown.javaClass)
    }
}
