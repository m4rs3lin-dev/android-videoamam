package ru.highlight.studio

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import ru.highlight.studio.data.ClipEntity
import ru.highlight.studio.data.ProjectEntity
import ru.highlight.studio.data.dao
import ru.highlight.studio.ui.MainActivity

@RunWith(RobolectricTestRunner::class)
class UiSmokeTest {
    private val compose = createAndroidComposeRule<MainActivity>()
    private val setup = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                val c = ApplicationProvider.getApplicationContext<android.content.Context>()
                WorkManagerTestInitHelper.initializeTestWorkManager(c)
                runBlocking {
                    val pid = c.dao.insertProject(ProjectEntity(title = "Тестовый стрим", sourceUri = "file:///none.mp4", ownsSource = false,
                        durationMs = 120_000, width = 1920, height = 1080, hasAudio = true))
                    c.dao.insertClip(ClipEntity(projectId = pid, startMs = 1000, endMs = 20_000, title = "Лучший клип"))
                }
                base.evaluate()
            }
        }
    }
    @get:Rule val chain: RuleChain = RuleChain.outerRule(setup).around(compose)

    @Test fun mainScreensOpenWithoutCrashing() {
        compose.onNodeWithText("Выбрать видео с телефона").assertExists()
        compose.onNodeWithText("Настройки").performClick()
        compose.onNodeWithText("Client ID").assertExists()
        compose.onNodeWithText("Ролики").performClick()
        compose.onNodeWithText("Очередь и готовые ролики").assertExists()
        compose.onNodeWithText("Twitch").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Проекты").performClick()
        compose.onNodeWithText("Тестовый стрим").performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(androidx.compose.ui.test.hasText("Поиск лучших моментов")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(androidx.compose.ui.test.hasScrollToNodeAction()).performScrollToNode(androidx.compose.ui.test.hasText("Монтаж"))
        compose.onNodeWithText("Монтаж").performClick()
        compose.waitForIdle()
        for (tab in listOf("Кадр", "Субтитры", "Расшифровка", "Звук", "Бренд", "Экспорт", "Обрезка")) {
            compose.onNode(androidx.compose.ui.test.hasText(tab) and androidx.compose.ui.test.SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)).performScrollTo().performClick()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Не обрезать слова и концовку").assertExists()
    }
}
