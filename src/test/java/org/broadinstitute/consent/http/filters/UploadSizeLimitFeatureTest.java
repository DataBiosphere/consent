package org.broadinstitute.consent.http.filters;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.FeatureContext;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.glassfish.jersey.media.multipart.FormDataParam;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class UploadSizeLimitFeatureTest {

  private final UploadSizeLimitFeature feature = new UploadSizeLimitFeature(100);

  @UploadSizeLimited
  void defaultLimit() {}

  @UploadSizeLimited(maxBytes = 300)
  void ownLimit() {}

  void notAnUpload() {}

  @UploadSizeLimited
  void withFields(
      @FormDataParam("dataset") String dataset,
      @FormDataParam("file") InputStream file,
      @FormDataParam("file") FormDataContentDisposition detail,
      @FormDataParam("files") List<FormDataBodyPart> files,
      @FormDataParam("tags") List<String> tags) {}

  @Test
  void testAnUploadGetsTheConfiguredLimit() throws Exception {
    assertEquals(100, registeredLimit("defaultLimit"));
  }

  // An endpoint can set its own limit.
  @Test
  void testAnUploadCanSetItsOwnLimit() throws Exception {
    assertEquals(300, registeredLimit("ownLimit"));
  }

  @Test
  void testOtherEndpointsAreNotBounded() throws Exception {
    FeatureContext context = mock(FeatureContext.class);

    feature.configure(resource("notAnUpload"), context);

    verify(context, never()).register(any(Object.class), anyInt());
  }

  // Only a field read whole into a value is capped; a streamed file is not.
  @Test
  void testTheFieldsReadWholeAreThoseBoundToAValue() throws Exception {
    Method method =
        UploadSizeLimitFeatureTest.class.getDeclaredMethod(
            "withFields",
            String.class,
            InputStream.class,
            FormDataContentDisposition.class,
            List.class,
            List.class);

    assertEquals(Set.of("dataset", "tags"), UploadSizeLimitFeature.fieldNames(method));
  }

  private long registeredLimit(String method) throws Exception {
    FeatureContext context = mock(FeatureContext.class);
    feature.configure(resource(method), context);
    ArgumentCaptor<Object> filter = ArgumentCaptor.forClass(Object.class);
    verify(context).register(filter.capture(), eq(Priorities.USER));
    return ((UploadSizeLimitFilter) filter.getValue()).maxBytes();
  }

  private static ResourceInfo resource(String method) throws Exception {
    Method resourceMethod = UploadSizeLimitFeatureTest.class.getDeclaredMethod(method);
    ResourceInfo info = mock(ResourceInfo.class);
    when(info.getResourceMethod()).thenReturn(resourceMethod);
    return info;
  }
}
