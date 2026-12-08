package com.aola.lab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;

import com.qcloud.cos.COSClient;
import com.qcloud.cos.model.COSObject;
import com.qcloud.cos.model.COSObjectInputStream;
import com.qcloud.cos.model.GetObjectRequest;
import com.qcloud.cos.model.ObjectMetadata;
import org.apache.http.client.methods.HttpGet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.mock.http.MockHttpOutputMessage;

class FileStoreCosStreamingTest {
    @TempDir
    Path tempDir;

    @Test
    void cosLoadReadsMetadataWithoutOpeningBodyAndStreamsThroughMessageConverter() throws Exception {
        COSClient client = mock(COSClient.class);
        ObjectMetadata metadata = new ObjectMetadata();
        metadata.setContentLength(8);
        when(client.getObjectMetadata("test-bucket", "legacy.mp4")).thenReturn(metadata);

        COSObject object = new COSObject();
        COSObjectInputStream cosStream = spy(new COSObjectInputStream(
                new ByteArrayInputStream(new byte[]{0, 1, 2, 3, 4, 5, 6, 7}), new HttpGet()));
        object.setObjectContent(cosStream);
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(object);

        FileStore store = new FileStore(tempDir.resolve("uploads").toString(),
                tempDir.resolve("videos").toString(), true, "test-bucket", "ap-shanghai",
                "test-id", "test-key", false, client);
        Resource resource = store.load("cos/legacy.mp4");

        assertThat(resource).isNotInstanceOf(ByteArrayResource.class);
        assertThat(resource.contentLength()).isEqualTo(8);
        verify(client, never()).getObject(any(GetObjectRequest.class));
        verify(client).getObjectMetadata("test-bucket", "legacy.mp4");
        MockHttpOutputMessage output = new MockHttpOutputMessage();
        new ResourceHttpMessageConverter().write(resource, MediaType.APPLICATION_OCTET_STREAM, output);
        assertThat(output.getBodyAsBytes()).containsExactly(0, 1, 2, 3, 4, 5, 6, 7);
        verify(cosStream).close();
        verify(cosStream, never()).abort();
        verify(client).getObject(any(GetObjectRequest.class));
        store.close();
    }

    @Test
    void cosStreamAbortsWhenClosedBeforeEndOfBody() throws Exception {
        COSClient client = mock(COSClient.class);
        ObjectMetadata metadata = new ObjectMetadata();
        metadata.setContentLength(8);
        when(client.getObjectMetadata("test-bucket", "legacy.mp4")).thenReturn(metadata);
        COSObject object = new COSObject();
        COSObjectInputStream cosStream = spy(new COSObjectInputStream(
                new ByteArrayInputStream(new byte[]{0, 1, 2, 3, 4, 5, 6, 7}), new HttpGet()));
        object.setObjectContent(cosStream);
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(object);

        FileStore store = new FileStore(tempDir.resolve("uploads").toString(),
                tempDir.resolve("videos").toString(), true, "test-bucket", "ap-shanghai",
                "test-id", "test-key", false, client);
        try (var input = store.load("cos/legacy.mp4").getInputStream()) {
            assertThat(input.read()).isZero();
        }
        verify(cosStream).abort();
        store.close();
    }

    @Test
    void cosRangeUsesRangedGetAndClosesAfterCompleteRead() throws Exception {
        COSClient client = mock(COSClient.class);
        ObjectMetadata metadata = new ObjectMetadata();
        metadata.setContentLength(8);
        when(client.getObjectMetadata("test-bucket", "video.mp4")).thenReturn(metadata);

        COSObject object = new COSObject();
        COSObjectInputStream cosStream = spy(new COSObjectInputStream(
                new ByteArrayInputStream(new byte[]{2, 3, 4}), new HttpGet()));
        object.setObjectContent(cosStream);
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(object);

        FileStore store = new FileStore(tempDir.resolve("uploads").toString(),
                tempDir.resolve("videos").toString(), true, "test-bucket", "ap-shanghai",
                "test-id", "test-key", false, client);
        Resource range = store.range(store.load("cos/video.mp4"), 2, 4);

        assertThat(range.contentLength()).isEqualTo(3);
        try (var input = range.getInputStream()) {
            assertThat(input.readAllBytes()).containsExactly(2, 3, 4);
        }
        ArgumentCaptor<GetObjectRequest> request = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(client).getObject(request.capture());
        assertThat(request.getValue().getRange()).containsExactly(2, 4);
        verify(cosStream).close();
        store.close();
    }
}
