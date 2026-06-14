package com.example.chat.infra.file

import java.io.File

/**
 * 角色文件归属与扫描的统一逻辑
 *
 * 大模型回复创建的文件、生成的图片按 roleId 分目录存储：
 * - 图片：filesDir/role_files/{roleId}/generated_image_*.png、selfie_*.png
 * - 创建的文件：filesDir/created_files/{roleId}/{ts}_{name}
 *
 * 历史兼容：重构前的文件平铺在 filesDir 根目录（generated_image_* / selfie_*）
 * 和 created_files/ 直属目录下，无角色信息，统一归到 [DEFAULT_ROLE_ID] 角色展示。
 */
object RoleFileStore {

    const val DEFAULT_ROLE_ID = "default"

    private const val IMAGE_ROOT = "role_files"
    private const val CREATED_ROOT = "created_files"

    // 历史平铺图片文件名前缀
    private val LEGACY_IMAGE_PREFIXES = listOf("generated_image_", "selfie_")

    /**
     * 角色生成图片的目录：filesDir/role_files/{roleId}/
     * 不存在时自动创建。
     */
    fun imageDir(filesDir: File, roleId: String): File {
        return File(File(filesDir, IMAGE_ROOT), roleId.ifBlank { DEFAULT_ROLE_ID }).apply {
            if (!exists()) mkdirs()
        }
    }

    /**
     * 角色创建文件的目录：filesDir/created_files/{roleId}/
     * 不存在时自动创建。
     */
    fun createdFileDir(filesDir: File, roleId: String): File {
        return File(File(filesDir, CREATED_ROOT), roleId.ifBlank { DEFAULT_ROLE_ID }).apply {
            if (!exists()) mkdirs()
        }
    }

    /**
     * 列出某角色名下的全部文件（图片 + 创建的文件）。
     *
     * default 角色额外包含历史平铺文件：
     * - filesDir 根目录的 generated_image_* / selfie_*
     * - created_files 直属目录下的文件
     */
    fun listFiles(filesDir: File, roleId: String): List<File> {
        val id = roleId.ifBlank { DEFAULT_ROLE_ID }
        val result = mutableListOf<File>()

        // 角色专属图片目录
        imageDir(filesDir, id).listFiles()?.filter { it.isFile }?.let { result.addAll(it) }
        // 角色专属创建文件目录
        createdFileDir(filesDir, id).listFiles()?.filter { it.isFile }?.let { result.addAll(it) }

        // default 角色兜底历史平铺文件
        if (id == DEFAULT_ROLE_ID) {
            filesDir.listFiles()?.filter { file ->
                file.isFile && LEGACY_IMAGE_PREFIXES.any { file.name.startsWith(it) }
            }?.let { result.addAll(it) }

            File(filesDir, CREATED_ROOT).listFiles()?.filter { it.isFile }?.let { result.addAll(it) }
        }

        return result
    }

    /**
     * 删除某角色名下的全部文件（含 default 的历史兜底文件）。
     * @return 删除的文件数量
     */
    fun clearRole(filesDir: File, roleId: String): Int {
        var count = 0
        listFiles(filesDir, roleId).forEach { if (it.delete()) count++ }
        return count
    }

    /**
     * 删除角色时调用：递归删除该角色的图片目录和创建文件目录。
     * default 角色不删除（其目录混有历史兜底文件，且 default 不可删）。
     */
    fun deleteRoleDir(filesDir: File, roleId: String) {
        val id = roleId.ifBlank { DEFAULT_ROLE_ID }
        if (id == DEFAULT_ROLE_ID) return
        File(File(filesDir, IMAGE_ROOT), id).deleteRecursively()
        File(File(filesDir, CREATED_ROOT), id).deleteRecursively()
    }
}
