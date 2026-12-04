package com.mobiweave.phone.protocol

/** CRC-16/IBM-3740（= CRC-16/CCITT-FALSE）：poly 0x1021，init 0xFFFF，不反转，无 xorout。 */
object MwCrc16 {

    fun compute(data: ByteArray, from: Int = 0, to: Int = data.size): Int {
        var crc = 0xFFFF
        for (i in from until to) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc and 0xFFFF
    }
}
