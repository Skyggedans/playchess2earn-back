package com.playchess2earn.chess.crypto.util

import org.web3j.abi.FunctionEncoder
import org.web3j.abi.FunctionReturnDecoder
import org.web3j.abi.TypeReference
import org.web3j.abi.datatypes.Address
import org.web3j.abi.datatypes.Bool
import org.web3j.abi.datatypes.Function
import org.web3j.abi.datatypes.generated.Uint256
import java.math.BigInteger


/**
 * Hand-rolled ERC-20 call encoding — the only two calls the wallet needs
 * (`transfer`, `balanceOf`). Avoids the web3j:contracts artifact; also sidesteps
 * USDT's non-standard `transfer` (no bool return) since we never decode it.
 */
object CryptoErc20 {
    /** `transfer(address,uint256)` call data — selector 0xa9059cbb. */
    fun transferData(to: String, amount: BigInteger): String =
        FunctionEncoder.encode(
            Function("transfer", listOf(Address(to), Uint256(amount)), listOf(object : TypeReference<Bool>() {}))
        )

    /** `balanceOf(address)` call data — selector 0x70a08231. */
    fun balanceOfData(owner: String): String =
        FunctionEncoder.encode(
            Function("balanceOf", listOf(Address(owner)), listOf(object : TypeReference<Uint256>() {}))
        )

    /** Decodes the uint256 returned by `balanceOf`. */
    fun decodeBalance(returnHex: String): BigInteger {
        val function = Function("balanceOf", emptyList(), listOf(object : TypeReference<Uint256>() {}))
        val decoded = FunctionReturnDecoder.decode(returnHex, function.outputParameters)

        return if (decoded.isEmpty()) BigInteger.ZERO else (decoded[0] as Uint256).value
    }
}
