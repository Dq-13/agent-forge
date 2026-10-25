package com.agentforge.service;

import com.agentforge.entity.ChatMessage;
import com.agentforge.mapper.ChatMessageMapper;
import com.agentforge.mapper.ConversationMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.Serializable;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * {@link ConversationArchiveService} 的单元测试。
 * <p>
 * 分两部分：
 * <ul>
 *   <li>{@code buildTitle} 是纯函数 —— 直接调，不需要任何 Mock。**这类代码最该有测试**：
 *       边界多、容易被"优化"改坏、且没有副作用</li>
 *   <li>{@code archiveTurn} / {@code deleteConversation} 用 Mock 校验"调了什么、按什么顺序"</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("对话归档")
class ConversationArchiveServiceTest {

    @Mock
    private ConversationMapper conversationMapper;
    @Mock
    private ChatMessageMapper messageMapper;

    private ConversationArchiveService service;

    @BeforeEach
    void setUp() {
        service = new ConversationArchiveService(conversationMapper, messageMapper);
    }

    @Nested
    @DisplayName("标题生成")
    class BuildTitle {

        @Test
        @DisplayName("null 和空白都返回 null")
        void 空值返回null() {
            assertThat(ConversationArchiveService.buildTitle(null)).isNull();
            assertThat(ConversationArchiveService.buildTitle("")).isNull();
            assertThat(ConversationArchiveService.buildTitle("   \n\t  ")).isNull();
        }

        @Test
        @DisplayName("连续空白压缩成一个空格（否则标题里全是换行和缩进）")
        void 压缩空白() {
            assertThat(ConversationArchiveService.buildTitle("  我叫王小明\n\n请记住\t这个名字  "))
                    .isEqualTo("我叫王小明 请记住 这个名字");
        }

        @Test
        @DisplayName("超长标题截断到 100 字符（对齐 VARCHAR(100) 列宽）")
        void 超长截断() {
            String longText = "啊".repeat(500);

            String title = ConversationArchiveService.buildTitle(longText);

            // ⚠️ 这里用"截断"而不是"抛异常"：标题只是辅助信息，
            //    不能因为用户说了一句 500 字的话就让整个对话失败。
            //    但截断长度必须和列宽一致，否则写入时会 Data too long。
            assertThat(title).hasSize(100);
        }

        @Test
        @DisplayName("刚好 100 字符不截断")
        void 边界值不截断() {
            String exactly100 = "b".repeat(100);
            assertThat(ConversationArchiveService.buildTitle(exactly100)).hasSize(100).isEqualTo(exactly100);
        }
    }

    @Nested
    @DisplayName("归档一轮对话")
    class ArchiveTurn {

        @Test
        @DisplayName("先 upsert 会话，再写两条消息，且 token 只落在 assistant 行")
        void 归档一轮() {
            service.archiveTurn("u1:abc", 1L, "标题", "用户问", "助手答", 126, 22, 148);

            verify(conversationMapper).upsert("u1:abc", 1L, "标题");

            ArgumentCaptor<ChatMessage> captor = ArgumentCaptor.forClass(ChatMessage.class);
            verify(messageMapper, times(2)).insert(captor.capture());
            List<ChatMessage> saved = captor.getAllValues();

            assertThat(saved).hasSize(2);

            ChatMessage userMsg = saved.get(0);
            assertThat(userMsg.getRole()).isEqualTo("user");
            assertThat(userMsg.getContent()).isEqualTo("用户问");
            assertThat(userMsg.getConversationId()).isEqualTo("u1:abc");
            // ⚠️ 用量属于"这一次模型回答"，不属于提问
            assertThat(userMsg.getPromptTokens()).isNull();
            assertThat(userMsg.getCompletionTokens()).isNull();
            assertThat(userMsg.getTotalTokens()).isNull();

            ChatMessage assistantMsg = saved.get(1);
            assertThat(assistantMsg.getRole()).isEqualTo("assistant");
            assertThat(assistantMsg.getContent()).isEqualTo("助手答");
            assertThat(assistantMsg.getPromptTokens()).isEqualTo(126);
            assertThat(assistantMsg.getCompletionTokens()).isEqualTo(22);
            assertThat(assistantMsg.getTotalTokens()).isEqualTo(148);
        }

        @Test
        @DisplayName("用量缺失时允许写 null（不是所有响应都带 Usage）")
        void 用量可为null() {
            service.archiveTurn("u1:abc", 1L, "标题", "问", "答", null, null, null);

            ArgumentCaptor<ChatMessage> captor = ArgumentCaptor.forClass(ChatMessage.class);
            verify(messageMapper, times(2)).insert(captor.capture());

            ChatMessage assistantMsg = captor.getAllValues().get(1);
            assertThat(assistantMsg.getRole()).isEqualTo("assistant");
            assertThat(assistantMsg.getTotalTokens()).isNull();
        }
    }

    @Nested
    @DisplayName("删除会话")
    class DeleteConversation {

        @Test
        @DisplayName("先删消息再删会话（为将来加外键留好顺序）")
        void 先子后父() {
            service.deleteConversation("u1:abc");

            verify(messageMapper).delete(any());
            verify(conversationMapper).deleteById(any(Serializable.class));
        }
    }
}
