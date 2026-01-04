package com.xml.guard.transform

import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.commons.AdviceAdapter
import org.objectweb.asm.commons.Method

abstract class OkHttpClassVisitorFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun createClassVisitor(
        classContext: ClassContext,
        nextClassVisitor: ClassVisitor
    ): ClassVisitor {
        return OkHttpClassVisitor(nextClassVisitor)
    }

    override fun isInstrumentable(classData: ClassData): Boolean {
//        println("isInstrumentable: ${classData.className}")
        // 对所有类进行插桩，因为我们不知道哪个类会调用OkHttp，排除自己
        return !classData.className.startsWith("com.kxyz.net.SafeOkhttpClient")
    }

    class OkHttpClassVisitor(nextVisitor: ClassVisitor) : ClassVisitor(Opcodes.ASM9, nextVisitor) {
        override fun visitMethod(
            access: Int,
            name: String,
            descriptor: String,
            signature: String?,
            exceptions: Array<out String>?
        ): MethodVisitor {
            val mv = super.visitMethod(access, name, descriptor, signature, exceptions)
            return OkHttpMethodVisitor(api, mv, access, name, descriptor)
        }
    }

    class OkHttpMethodVisitor(
        api: Int,
        mv: MethodVisitor?,
        access: Int,
        name: String?,
        descriptor: String?
    ) : AdviceAdapter(api, mv, access, name, descriptor) {

        private val okHttpCallType = Type.getType("Lokhttp3/Call;")
        private val executeMethod = Method("execute", "()Lokhttp3/Response;")
        private val safeExecuteMethod = Method(
            "execute",
            "(Lokhttp3/Call;)Lokhttp3/Response;"
        )
        private val safeOkHttpClientType = Type.getType("Lcom/kxyz/net/SafeOkhttpClient;")

        override fun visitMethodInsn(
            opcode: Int,
            owner: String,
            name: String,
            descriptor: String,
            isInterface: Boolean
        ) {

//            // 检查是否是OkHttp Call.execute()方法调用
//            if (opcode == INVOKEINTERFACE &&
//                owner == okHttpCallType.internalName &&
//                name == executeMethod.name &&
//                descriptor == executeMethod.descriptor
//            ) {
//                println("find okhttp call : $opcode $owner $name $descriptor $isInterface")
//                // 替换为调用SafeOkhttpClient.execute()
//                visitMethodInsn(
//                    INVOKESTATIC,
//                    safeOkHttpClientType.internalName,
//                    safeExecuteMethod.name,
//                    safeExecuteMethod.descriptor,
//                    false
//                )
//            } else {
//                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
//            }
            if (name.contains("getFileSize")){
                println("visitMethodInsn: $opcode ,$owner, $name, $descriptor ,$isInterface")
            }
            if ((opcode == INVOKEINTERFACE || opcode == INVOKEVIRTUAL) &&
                name == "execute" &&
                descriptor == "()Lokhttp3/Response;"
            ) {
                println("find okhttp call : $opcode $owner $name $descriptor $isInterface")
                // 替换成 SafeOkHttpClient.execute
                visitMethodInsn(
                    INVOKESTATIC,
                    "com/kxyz/net/SafeOkhttpClient",
                    "execute",
                    "(Lokhttp3/Call;)Lokhttp3/Response;",
                    false
                )
            } else {
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
            }
        }
    }
}