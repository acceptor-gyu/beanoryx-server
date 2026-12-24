package com.beanoryx

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.LockModeType
import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.PositiveOrZero
import jakarta.validation.constraints.Size
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.time.LocalDate

@Entity
class Bean(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    val name: String,
    val roaster: String,
    val origin: String,
    val variety: String,
    val process: String,
    val tastingNotes: String,
    val roastedOn: LocalDate?,
    val restFromDays: Int,
    val restToDays: Int,
    @Column(name = "weight_g")
    val weightG: BigDecimal,
    @Column(name = "remaining_g")
    var remainingG: BigDecimal,
)

@Entity
class PriceQuote(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    val beanId: Long,
    val seller: String,
    val priceWon: Int,
    @Column(name = "weight_g")
    val weightG: BigDecimal,
    val url: String,
    val checkedOn: LocalDate,
)

interface BeanRepository : JpaRepository<Bean, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Bean b where b.id = :id")
    fun findForUpdate(id: Long): Bean?
}

interface PriceQuoteRepository : JpaRepository<PriceQuote, Long>

data class BeanRequest(
    @field:NotBlank @field:Size(max = 100) val name: String,
    @field:Size(max = 100) val roaster: String = "",
    @field:Size(max = 100) val origin: String = "",
    @field:Size(max = 100) val variety: String = "",
    @field:Size(max = 100) val process: String = "",
    @field:Size(max = 500) val tastingNotes: String = "",
    val roastedOn: LocalDate? = null,
    @field:PositiveOrZero val restFromDays: Int,
    @field:PositiveOrZero val restToDays: Int,
    @field:Positive @field:DecimalMax("99999") val weightG: BigDecimal,
    @field:PositiveOrZero @field:DecimalMax("99999") val remainingG: BigDecimal,
) {
    fun toEntity(id: Long? = null): Bean {
        if (restFromDays > restToDays) throw badRequest("마시기 좋은 기간의 시작이 끝보다 늦습니다.")
        return Bean(
            id, name.trim(), roaster, origin, variety, process, tastingNotes,
            roastedOn, restFromDays, restToDays, weightG, remainingG,
        )
    }
}

data class PriceRequest(
    @field:NotBlank @field:Size(max = 100) val seller: String,
    @field:Positive val priceWon: Int,
    @field:Positive @field:DecimalMax("99999") val weightG: BigDecimal,
    // 화면에서 링크로 쓰므로 http(s)만 허용한다.
    @field:Size(max = 500) @field:Pattern(regexp = "^(https?://\\S+)?$") val url: String = "",
    val checkedOn: LocalDate,
)

@RestController
@RequestMapping("/api")
class BeanController(private val beans: BeanRepository, private val prices: PriceQuoteRepository) {
    @GetMapping("/beans")
    fun list(): List<Bean> = beans.findAll(Sort.by("id").descending())

    @PostMapping("/beans")
    @ResponseStatus(HttpStatus.CREATED)
    fun create(@Valid @RequestBody request: BeanRequest): Bean = beans.save(request.toEntity())

    @PutMapping("/beans/{id}")
    fun update(@PathVariable id: Long, @Valid @RequestBody request: BeanRequest): Bean {
        if (!beans.existsById(id)) throw notFound("원두를")
        return beans.save(request.toEntity(id))
    }

    @DeleteMapping("/beans/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(@PathVariable id: Long) = beans.deleteById(id)

    @GetMapping("/prices")
    fun listPrices(): List<PriceQuote> = prices.findAll()

    @PostMapping("/beans/{id}/prices")
    @ResponseStatus(HttpStatus.CREATED)
    fun addPrice(@PathVariable id: Long, @Valid @RequestBody request: PriceRequest): PriceQuote {
        if (!beans.existsById(id)) throw notFound("원두를")
        return prices.save(
            PriceQuote(null, id, request.seller.trim(), request.priceWon, request.weightG, request.url, request.checkedOn),
        )
    }

    @DeleteMapping("/prices/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deletePrice(@PathVariable id: Long) = prices.deleteById(id)
}
