package org.broadinstitute.consent.http.filters;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import org.broadinstitute.consent.http.exceptions.RequestTooLargeException;
import org.junit.jupiter.api.Test;

/**
 * Pins how much of a request body the bounded stream takes before it refuses it: never more than
 * the limit plus the one byte that shows the body is past it, whatever buffer the reader asks for.
 * Each body is a {@link ByteArrayInputStream}, so what is left in it is what was never read.
 */
class BoundedEntityStreamTest {

  private static final int LIMIT = 64_000;
  private static final String MESSAGE = "Request is too large.";

  /** Jersey's readers ask for 8 KiB at a time. */
  private static final int READER_BUFFER = 8_192;

  // A body just past the limit, read as Jersey reads one, is refused before its last bytes are
  // taken. Without the clamp the final 8 KiB read takes all 65,000 bytes before the count is
  // checked, so the whole body is read and only then refused.
  @Test
  void testABodyJustPastTheLimitIsRefusedBeforeItIsReadWhole() {
    ByteArrayInputStream body = body(65_000);
    InputStream bounded = new BoundedEntityStream(body, LIMIT, MESSAGE);

    RequestTooLargeException e =
        assertThrows(RequestTooLargeException.class, () -> readInBuffers(bounded));

    assertEquals(MESSAGE, e.getMessage());
    assertEquals(LIMIT + 1, taken(body, 65_000));
  }

  // However large the body, and however much the reader asks for at once, no more than the limit
  // plus one byte is taken.
  @Test
  void testALargeBodyReadAllAtOnceStopsOneBytePastTheLimit() {
    ByteArrayInputStream body = body(1_000_000);
    InputStream bounded = new BoundedEntityStream(body, LIMIT, MESSAGE);

    assertThrows(RequestTooLargeException.class, bounded::readAllBytes);

    assertEquals(LIMIT + 1, taken(body, 1_000_000));
  }

  @Test
  void testASkipPastTheLimitStopsOneBytePastIt() {
    ByteArrayInputStream body = body(1_000_000);
    InputStream bounded = new BoundedEntityStream(body, LIMIT, MESSAGE);

    assertThrows(RequestTooLargeException.class, () -> bounded.skip(Long.MAX_VALUE));

    assertEquals(LIMIT + 1, taken(body, 1_000_000));
  }

  @Test
  void testReadingByteByByteIsRefusedOnTheBytePastTheLimit() throws IOException {
    ByteArrayInputStream body = body(LIMIT + 10);
    InputStream bounded = new BoundedEntityStream(body, LIMIT, MESSAGE);
    for (int i = 0; i < LIMIT; i++) {
      bounded.read();
    }

    assertThrows(RequestTooLargeException.class, bounded::read);

    assertEquals(LIMIT + 1, taken(body, LIMIT + 10));
  }

  // The clamp asks for one byte past what is left, so a body that ends at the limit still reads
  // whole, then ends, even when the reader asks for more than is left.
  @Test
  void testABodyAtTheLimitIsReadWholeAndEnds() throws IOException {
    byte[] content = new byte[LIMIT];
    content[LIMIT - 1] = 7;
    InputStream bounded =
        new BoundedEntityStream(new ByteArrayInputStream(content), LIMIT, MESSAGE);

    assertArrayEquals(content, readInBuffers(bounded));
    assertEquals(-1, bounded.read(new byte[READER_BUFFER], 0, READER_BUFFER));
    assertEquals(-1, bounded.read());
  }

  // Once refused, the stream stays refused, and takes nothing more from the body.
  @Test
  void testEveryReadAfterTheRefusalIsRefused() {
    ByteArrayInputStream body = body(1_000_000);
    InputStream bounded = new BoundedEntityStream(body, LIMIT, MESSAGE);
    assertThrows(RequestTooLargeException.class, () -> readInBuffers(bounded));

    assertThrows(RequestTooLargeException.class, bounded::read);
    assertThrows(RequestTooLargeException.class, () -> bounded.read(new byte[READER_BUFFER], 0, 1));
    assertThrows(RequestTooLargeException.class, () -> bounded.skip(1));

    assertEquals(LIMIT + 1, taken(body, 1_000_000));
  }

  // A limit of Long.MAX_VALUE, as a config might set to mean no limit, reads the body as usual:
  // what is left plus one byte must not overflow to a read of nothing.
  @Test
  void testTheLargestLimitReadsTheBodyWhole() throws IOException {
    byte[] content = new byte[100_000];
    InputStream bounded =
        new BoundedEntityStream(new ByteArrayInputStream(content), Long.MAX_VALUE, MESSAGE);

    assertArrayEquals(content, bounded.readAllBytes());
  }

  private static ByteArrayInputStream body(int bytes) {
    return new ByteArrayInputStream(new byte[bytes]);
  }

  /** The bytes the bounded stream took from the body. */
  private static int taken(ByteArrayInputStream body, int size) {
    return size - body.available();
  }

  /** Reads to the end the way Jersey's readers do: a fixed buffer, filled again and again. */
  private static byte[] readInBuffers(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buffer = new byte[READER_BUFFER];
    int count;
    while ((count = in.read(buffer, 0, buffer.length)) != -1) {
      out.write(buffer, 0, count);
    }
    return out.toByteArray();
  }
}
