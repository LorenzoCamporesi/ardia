package com.ardia.android.browse

internal object SectionPageState {
    fun write(sectionId: String?, bytes: ByteArray): ByteArray = prefix(sectionId) + bytes

    fun read(sectionId: String?, bytes: ByteArray?): ByteArray? {
        bytes ?: return null
        val header = prefix(sectionId)
        if (bytes.size <= header.size || header.indices.any { bytes[it] != header[it] }) return null
        return bytes.copyOfRange(header.size, bytes.size)
    }

    private fun prefix(sectionId: String?): ByteArray = "orlo-page-v1:${sectionId.orEmpty()}\n".encodeToByteArray()
}
