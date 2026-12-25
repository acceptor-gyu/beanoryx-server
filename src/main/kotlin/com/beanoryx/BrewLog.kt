package com.beanoryx

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.PositiveOrZero
import jakarta.validation.constraints.Size
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.time.Instant

@Entity
class BrewLog(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    val beanId: Long?,
    val beanName: String?,
    val recipeId: Long?,
    val recipeName: String?,
    val brewedAt: Instant,
    @Column(name = "dose_g")
    val doseG: BigDecimal,
    /** 원두 재고에서 실제로 뺀 양. 재고가 모자랐다면 doseG보다 작다. */
    @Column(name = "deducted_g")
    val deductedG: BigDecimal,
    val seconds: Int?,
    val rating: Int,
    val acidity: Int,
    val body: Int,
    val memo: String,
)

interface BrewLogRepository : JpaRepository<BrewLog, Long>

data class BrewRequest(
    val beanId: Long? = null,
    val recipeId: Long? = null,
    @field:Positive @field:DecimalMax("99999") val doseG: BigDecimal,
    @field:PositiveOrZero val seconds: Int? = null,
    @field:Min(1) @field:Max(5) val rating: Int,
    @field:Min(0) @field:Max(10) val acidity: Int,
    @field:Min(0) @field:Max(10) val body: Int,
    @field:Size(max = 1000) val memo: String = "",
)

@Service
class BrewService(
    private val brews: BrewLogRepository,
    private val beans: BeanRepository,
    private val recipes: RecipeRepository,
) {
    /** 추출을 기록하고 쓴 만큼 원두 재고를 줄인다. */
    @Transactional
    fun record(request: BrewRequest): BrewLog {
        val bean = request.beanId?.let { beans.findForUpdate(it) ?: throw notFound("원두를") }
        val recipe = request.recipeId?.let { recipes.findById(it).orElseThrow { notFound("레시피를") } }
        val deducted = bean?.remainingG?.min(request.doseG) ?: BigDecimal.ZERO
        bean?.let { it.remainingG -= deducted }
        return brews.save(
            BrewLog(
                null, bean?.id, bean?.name, recipe?.id, recipe?.name, Instant.now(), request.doseG, deducted,
                request.seconds, request.rating, request.acidity, request.body, request.memo,
            ),
        )
    }

    /** 기록을 지우고 줄였던 재고를 되돌린다. */
    @Transactional
    fun delete(id: Long) {
        val brew = brews.findById(id).orElse(null) ?: return
        brew.beanId?.let { beans.findForUpdate(it) }?.let { it.remainingG += brew.deductedG }
        brews.delete(brew)
    }
}

@RestController
@RequestMapping("/api/brews")
class BrewController(private val brews: BrewLogRepository, private val service: BrewService) {
    @GetMapping
    fun list(): List<BrewLog> = brews.findAll(Sort.by("id").descending())

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(@Valid @RequestBody request: BrewRequest): BrewLog = service.record(request)

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(@PathVariable id: Long) = service.delete(id)
}
