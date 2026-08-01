package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus

class CryptoAddressServiceTest {
    private val cryptoAddressRepository = mock(CryptoAddressRepository::class.java)
    private val cryptoMasterSeedService = mock(CryptoMasterSeedService::class.java)
    private val ethGenerator = mock(CryptoAddressGenerator::class.java)

    private fun <T> nn(value: T?): T = value as T

    private fun user(id: Long) = User(id = id, email = "u$id@example.com", nickname = "u$id", roles = listOf(UserRole.USER))

    private fun service(ethEnabled: Boolean): CryptoAddressService {
        given(ethGenerator.network).willReturn(CryptoNetwork.ETH)

        val properties =
            CryptoProperties(
                networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = ethEnabled)),
            )

        return CryptoAddressService(cryptoAddressRepository, cryptoMasterSeedService, properties, listOf(ethGenerator))
    }

    @Test
    fun `returns the existing address without deriving a new one`() {
        val user = user(1L)
        val existing =
            CryptoAddress(
                user = user,
                network = CryptoNetwork.ETH,
                address = "0xabc",
                derivationIndex = 1L,
                derivationPath = "m/44'/60'/0'/0/1",
            )
        given(cryptoAddressRepository.findByUserIdAndNetwork(1L, CryptoNetwork.ETH)).willReturn(existing)

        assertThat(service(true).getOrCreate(user, CryptoNetwork.ETH)).isSameAs(existing)

        verify(ethGenerator, never()).generate(anyLong())
    }

    @Test
    fun `derives and persists the address on first request, keyed on the user id`() {
        val user = user(5L)
        given(cryptoAddressRepository.findByUserIdAndNetwork(5L, CryptoNetwork.ETH)).willReturn(null)
        given(ethGenerator.generate(5L)).willReturn("0xDEADBEEF")
        given(cryptoMasterSeedService.derivationPath(CryptoNetwork.ETH, 5L)).willReturn("m/44'/60'/0'/0/5")
        given(cryptoAddressRepository.saveAndFlush(nn(any(CryptoAddress::class.java))))
            .willAnswer { inv -> inv.getArgument<CryptoAddress>(0) }

        val result = service(true).getOrCreate(user, CryptoNetwork.ETH)

        assertThat(result.address).isEqualTo("0xDEADBEEF")
        assertThat(result.derivationIndex).isEqualTo(5L)
        assertThat(result.derivationPath).isEqualTo("m/44'/60'/0'/0/5")
    }

    @Test
    fun `refuses to derive on a disabled network with a 400, not a server fault`() {
        val user = user(9L)
        given(cryptoAddressRepository.findByUserIdAndNetwork(9L, CryptoNetwork.ETH)).willReturn(null)

        // Must be an ApiException: an unhandled exception re-dispatches to /error,
        // which the security catch-all answers with 401 — and the client reads
        // that as a dead session and signs the user out.
        assertThatThrownBy { service(false).getOrCreate(user, CryptoNetwork.ETH) }
            .isInstanceOf(ApiException::class.java)
            .extracting { (it as ApiException).statusCode }
            .isEqualTo(HttpStatus.BAD_REQUEST)
    }

    @Test
    fun `loses the create race and returns the winner's row`() {
        val user = user(7L)
        val winner =
            CryptoAddress(
                user = user,
                network = CryptoNetwork.ETH,
                address = "0xWINNER",
                derivationIndex = 7L,
                derivationPath = "m/44'/60'/0'/0/7",
            )
        given(cryptoAddressRepository.findByUserIdAndNetwork(7L, CryptoNetwork.ETH)).willReturn(null, winner)
        given(ethGenerator.generate(7L)).willReturn("0xMINE")
        given(cryptoMasterSeedService.derivationPath(CryptoNetwork.ETH, 7L)).willReturn("m/44'/60'/0'/0/7")
        given(cryptoAddressRepository.saveAndFlush(nn(any(CryptoAddress::class.java))))
            .willThrow(DataIntegrityViolationException("duplicate"))

        assertThat(service(true).getOrCreate(user, CryptoNetwork.ETH)).isSameAs(winner)
    }
}
