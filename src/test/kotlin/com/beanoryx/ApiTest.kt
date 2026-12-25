package com.beanoryx

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper

@SpringBootTest
@AutoConfigureMockMvc
class ApiTest(@Autowired val mvc: MockMvc, @Autowired val json: JsonMapper) {
    @TestConfiguration
    class Containers {
        @Bean
        @ServiceConnection
        fun postgres() = PostgreSQLContainer("postgres:18-alpine")
    }

    private fun create(path: String, body: String): Long {
        val response = mvc.post(path) { contentType = MediaType.APPLICATION_JSON; content = body }
            .andExpect { status { isCreated() } }.andReturn().response.contentAsString
        return json.readTree(response)["id"].asLong()
    }

    private fun bean(weight: Int = 200, remaining: Int? = weight, from: Int = 7, to: Int = 30) =
        """{"name":"예가체프","roastedOn":"2026-12-01","restFromDays":$from,"restToDays":$to,"weightG":$weight,"remainingG":$remaining}"""

    private fun brew(beanId: Long, dose: Int, recipeId: Long? = null) =
        """{"beanId":$beanId,"recipeId":$recipeId,"doseG":$dose,"rating":4,"acidity":7,"body":3}"""

    private fun recipe(name: String, steps: String, parentId: Long? = null) =
        """{"name":"$name","method":"DRIP","doseG":20,"waterG":300,"parentId":$parentId,"steps":[$steps]}"""

    private fun expectRemaining(id: Long, grams: Double) {
        mvc.get("/api/beans").andExpect { jsonPath("$[?(@.id == $id)].remainingG") { value(grams) } }
    }

    @Test
    fun `추출을 기록하면 재고가 줄고 지우면 돌아온다`() {
        val id = create("/api/beans", bean(weight = 200))
        val brewId = create("/api/brews", brew(id, 20))
        expectRemaining(id, 180.0)
        mvc.delete("/api/brews/$brewId").andExpect { status { isNoContent() } }
        expectRemaining(id, 200.0)
    }

    @Test
    fun `재고보다 많이 써도 0에서 멈추고 뺀 만큼만 돌아온다`() {
        val id = create("/api/beans", bean(weight = 200, remaining = 5))
        val brewId = create("/api/brews", brew(id, 20))
        expectRemaining(id, 0.0)
        mvc.delete("/api/brews/$brewId")
        expectRemaining(id, 5.0)
    }

    private fun updateBean(id: Long, body: String) =
        mvc.put("/api/beans/$id") { contentType = MediaType.APPLICATION_JSON; content = body }

    @Test
    fun `남은 무게 없이 원두를 수정하면 그사이 줄어든 재고가 유지된다`() {
        val id = create("/api/beans", bean(weight = 200))
        val brewId = create("/api/brews", brew(id, 20))
        updateBean(id, """{"name":"새 이름","restFromDays":7,"restToDays":30,"weightG":200}""").andExpect {
            status { isOk() }
            jsonPath("$.name") { value("새 이름") }
            jsonPath("$.remainingG") { value(180.0) }
        }
        expectRemaining(id, 180.0)
        mvc.delete("/api/brews/$brewId").andExpect { status { isNoContent() } }
        expectRemaining(id, 200.0)
    }

    @Test
    fun `남은 무게를 보내면 그 값으로 바뀐다`() {
        val id = create("/api/beans", bean(weight = 200))
        updateBean(id, bean(weight = 200, remaining = 150)).andExpect { status { isOk() } }
        expectRemaining(id, 150.0)
    }

    @Test
    fun `남은 무게 없이 추가하면 구매 무게로 시작하고 없는 원두 수정은 404다`() {
        expectRemaining(create("/api/beans", bean(weight = 250, remaining = null)), 250.0)
        updateBean(999_999, bean()).andExpect { status { isNotFound() } }
    }

    @Test
    fun `레시피 단계는 순서대로 저장되고 수정하면 교체된다`() {
        val id = create("/api/recipes", recipe("기본", """{"label":"뜸","durationSec":30,"waterToG":40},{"label":"1차","durationSec":40}"""))
        mvc.put("/api/recipes/$id") {
            contentType = MediaType.APPLICATION_JSON
            content = recipe("기본", """{"label":"한번에","durationSec":120,"waterToG":300}""")
        }.andExpect { status { isOk() } }
        mvc.get("/api/recipes").andExpect {
            jsonPath("$[?(@.id == $id)].steps.length()") { value(1) }
            jsonPath("$[?(@.id == $id)].steps[0].label") { value("한번에") }
        }
    }

    @Test
    fun `원본 레시피와 원두를 지워도 변형과 기록은 남는다`() {
        val parent = create("/api/recipes", recipe("원본", ""))
        val child = create("/api/recipes", recipe("변형", "", parent))
        val beanId = create("/api/beans", bean())
        val brewId = create("/api/brews", brew(beanId, 20, parent))
        mvc.delete("/api/recipes/$parent").andExpect { status { isNoContent() } }
        mvc.delete("/api/beans/$beanId").andExpect { status { isNoContent() } }
        mvc.get("/api/recipes").andExpect { jsonPath("$[?(@.id == $child)].name") { value("변형") } }
        mvc.get("/api/brews").andExpect {
            jsonPath("$[?(@.id == $brewId)].beanName") { value("예가체프") }
            jsonPath("$[?(@.id == $brewId)].recipeName") { value("원본") }
        }
        mvc.delete("/api/brews/$brewId").andExpect { status { isNoContent() } }
    }

    @Test
    fun `잘못된 값은 400으로 거절한다`() {
        val id = create("/api/beans", bean())
        fun rejects(path: String, body: String) = mvc.post(path) {
            contentType = MediaType.APPLICATION_JSON
            content = body
        }.andExpect { status { isBadRequest() } }
        rejects("/api/beans", bean(from = 30, to = 7))
        rejects("/api/beans", bean(weight = 0))
        rejects("/api/beans/$id/prices", """{"seller":"A","priceWon":1000,"weightG":200,"url":"javascript:alert(1)","checkedOn":"2026-12-24"}""")
        create("/api/beans/$id/prices", """{"seller":"A","priceWon":1000,"weightG":200,"url":"https://example.com/a","checkedOn":"2026-12-24"}""")
    }
}
