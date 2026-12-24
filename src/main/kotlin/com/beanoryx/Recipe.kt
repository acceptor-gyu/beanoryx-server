package com.beanoryx

import jakarta.persistence.CollectionTable
import jakarta.persistence.Column
import jakarta.persistence.ElementCollection
import jakarta.persistence.Embeddable
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.OrderColumn
import jakarta.validation.Valid
import jakarta.validation.constraints.DecimalMax
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.PositiveOrZero
import jakarta.validation.constraints.Size
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.repository.JpaRepository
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

enum class BrewMethod { DRIP, ESPRESSO, OTHER }

@Embeddable
class RecipeStep(
    val label: String,
    val durationSec: Int,
    /** 이 단계가 끝날 때 저울에 보여야 하는 누적 물 무게 */
    @Column(name = "water_to_g")
    val waterToG: BigDecimal?,
)

@Entity
class Recipe(
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    val name: String,
    @Enumerated(EnumType.STRING)
    val method: BrewMethod,
    @Column(name = "dose_g")
    val doseG: BigDecimal,
    @Column(name = "water_g")
    val waterG: BigDecimal,
    @Column(name = "temp_c")
    val tempC: Int?,
    val grinder: String?,
    val grindClicks: Int?,
    val memo: String,
    /** 다른 레시피를 변형해 만들었다면 원본의 id */
    val parentId: Long?,
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "recipe_step", joinColumns = [JoinColumn(name = "recipe_id")])
    @OrderColumn(name = "position")
    val steps: MutableList<RecipeStep>,
)

interface RecipeRepository : JpaRepository<Recipe, Long>

data class StepRequest(
    @field:NotBlank @field:Size(max = 100) val label: String,
    @field:Positive @field:Max(86400) val durationSec: Int,
    @field:PositiveOrZero @field:DecimalMax("99999") val waterToG: BigDecimal? = null,
)

data class RecipeRequest(
    @field:NotBlank @field:Size(max = 100) val name: String,
    val method: BrewMethod,
    @field:Positive @field:DecimalMax("99999") val doseG: BigDecimal,
    @field:Positive @field:DecimalMax("99999") val waterG: BigDecimal,
    @field:Min(0) @field:Max(100) val tempC: Int? = null,
    @field:Size(max = 30) val grinder: String? = null,
    @field:PositiveOrZero val grindClicks: Int? = null,
    @field:Size(max = 1000) val memo: String = "",
    val parentId: Long? = null,
    @field:Valid @field:Size(max = 30) val steps: List<StepRequest> = emptyList(),
) {
    fun toEntity(id: Long? = null, parentId: Long? = this.parentId) = Recipe(
        id, name.trim(), method, doseG, waterG, tempC, grinder, grindClicks, memo, parentId,
        steps.map { RecipeStep(it.label.trim(), it.durationSec, it.waterToG) }.toMutableList(),
    )
}

@RestController
@RequestMapping("/api/recipes")
class RecipeController(private val recipes: RecipeRepository) {
    @GetMapping
    fun list(): List<Recipe> = recipes.findAll(Sort.by("id").descending())

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun create(@Valid @RequestBody request: RecipeRequest): Recipe {
        if (request.parentId != null && !recipes.existsById(request.parentId)) throw notFound("원본 레시피를")
        return recipes.save(request.toEntity())
    }

    @PutMapping("/{id}")
    fun update(@PathVariable id: Long, @Valid @RequestBody request: RecipeRequest): Recipe {
        val current = recipes.findById(id).orElseThrow { notFound("레시피를") }
        return recipes.save(request.toEntity(id, current.parentId))
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(@PathVariable id: Long) = recipes.deleteById(id)
}
