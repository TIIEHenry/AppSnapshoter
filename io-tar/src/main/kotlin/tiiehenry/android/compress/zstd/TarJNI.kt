package tiiehenry.android.compress.zstd

import androidx.annotation.Keep

@Keep
object TarJNI {

    init {
        System.loadLibrary("tar-jni")
    }

    /** Absolute path of the extracted `libtar-cli.so`. Empty clears the override. */
    external fun bindExecutable(path: String)

    /**
     * @param pipeFile 管道文件，注意不能直接在参数中指定管道文件，只能将管道文件作为stdin输入，pipeFile会重定向到stdin
     */
    external fun callCli(pipeFile: String?, stdOut: String, stdErr: String, argv: Array<String>): Int

    /** The descriptor is borrowed; the parent keeps ownership and the child closes its copy. */
    external fun callCliWithInputFd(inputFd: Int, stdOut: String, stdErr: String, argv: Array<String>): Int
}
