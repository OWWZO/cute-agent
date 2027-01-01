package org.wwz.ai.infrastructure.adapter.repository;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.catalog.model.AiClientModelConfig;
import org.wwz.ai.domain.auth.entity.UserAccount;
import org.wwz.ai.infrastructure.adapter.repository.catalog.CatalogModelConfigRepository;
import org.wwz.ai.infrastructure.dao.IUserAccountDao;
import org.wwz.ai.infrastructure.dao.catalog.IAiClientModelConfigDao;
import org.wwz.ai.infrastructure.dao.po.UserAccountPO;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** spec 034 第 6 批 T069：哈希原样迁入凭据表、探测落 work item。 */
public class Batch6IdentityProviderTest {

    @Test
    public void registerStoresBcryptHashUnchangedInCredentials() {
        IUserAccountDao dao = mock(IUserAccountDao.class);
        when(dao.insert(any(UserAccountPO.class))).thenReturn(1);
        UserAccountRepository repository = new UserAccountRepository(dao);
        String bcrypt = "$2a$10$abcdefghijklmnopqrstuuVZp6Jkq0e0e0e0e0e0e0e0e0e0e0e0e";
        repository.save(UserAccount.builder()
                .userId("user-1").loginName("alice").passwordHash(bcrypt)
                .tokenDigest("digest-1").status(1).role("USER")
                .firstSeenAt(LocalDateTime.now()).lastSeenAt(LocalDateTime.now())
                .build());
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(dao).insertCredential(eq("user-1"), eq("password"), hash.capture(), any());
        Assert.assertEquals(bcrypt, hash.getValue());
        verify(dao).insertCredential(eq("user-1"), eq("token_digest"), eq("digest-1"), any());
        verify(dao).insertIdentityEvent(eq("user-1"), eq("identity_registered"), any());
    }

    @Test
    public void probeRecordsWorkItemAndEvent() {
        IAiClientModelConfigDao dao = mock(IAiClientModelConfigDao.class);
        CatalogModelConfigRepository repository = new CatalogModelConfigRepository(dao);
        AiClientModelConfig model = AiClientModelConfig.builder()
                .modelId("m-1").apiId("api-1").responsesProbeStatus("PASSED")
                .responsesProbeAt(LocalDateTime.now()).build();
        repository.recordProbeWorkItem(model, true, 42L);
        verify(dao).insertProbeWorkItem(anyString(), eq("m-1"), eq("api-1"), eq("PASSED"),
                eq("completed"), eq(null), eq(42L), any());
        verify(dao).insertProbeEvent(anyString(), eq("m-1"), eq("api-1"), eq("PASSED"), any());
    }
}
