package com.lifetrenz.darp.archiveformat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The codec's own decoder for a char(n)[] value in PostgreSQL binary array format (the driver cannot read it). Built
 * from hand-made bytes, so every malformed shape is tried without a database: bad sizes, leftover bytes, truncation.
 */
class PgRowCodecBinaryCharArrayDecoderTest {

    private static final int BPCHAR = 1042;

    private static byte[] value(int[] sizes, int... lengthsAndPayload) throws IOException {
        return value(sizes, new byte[0], lengthsAndPayload);
    }

    /** Header (dimensions, flags, element type, size and lower bound per dimension) then the given int words, then bytes. */
    private static byte[] value(int[] sizes, byte[] tail, int... words) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(sizes.length);
        out.writeInt(0);
        out.writeInt(BPCHAR);
        for (int size : sizes) {
            out.writeInt(size);
            out.writeInt(1);
        }
        for (int word : words) {
            out.writeInt(word);
        }
        out.write(tail);
        return bytes.toByteArray();
    }

    private static byte[] element(String text) throws IOException {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new DataOutputStream(bytes).writeInt(utf8.length);
        bytes.write(utf8);
        return bytes.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static void refused(byte[] raw) {
        assertThatThrownBy(() -> PgRowCodec.decodeBinaryCharArray(raw, "col_x")).isInstanceOf(RecordCodecException.class)
                .hasMessageContaining("'col_x'");
    }

    @Test
    void aWellFormedOneDimensionalValueWithANullIsDecoded() throws IOException {
        byte[] raw = concat(value(new int[] {2}), element("ab "), new byte[] {-1, -1, -1, -1});
        assertThat(PgRowCodec.decodeBinaryCharArray(raw, "c")).isEqualTo(Arrays.asList("ab ", null));
    }

    @Test
    void aWellFormedTwoDimensionalValueIsDecodedInRowMajorOrder() throws IOException {
        byte[] raw = concat(value(new int[] {2, 2}), element("a"), element("b"), element("c"), element("d"));
        assertThat(PgRowCodec.decodeBinaryCharArray(raw, "c"))
                .isEqualTo(List.of(List.of("a", "b"), List.of("c", "d")));
    }

    @Test
    void anEmptyArrayIsDecodedAndBytesAfterItsHeaderAreRefused() throws IOException {
        assertThat(PgRowCodec.decodeBinaryCharArray(value(new int[0]), "c")).isEmpty();
        refused(concat(value(new int[0]), new byte[] {0}));
    }

    @Test
    void leftoverBytesAfterTheLastElementAreRefused() throws IOException {
        refused(concat(value(new int[] {1}), element("ab "), new byte[] {7}));
        refused(concat(value(new int[] {1}), element("ab "), element("extra")));
    }

    @Test
    void badSizesAreRefusedBeforeAnythingIsAllocated() throws IOException {
        refused(value(new int[] {Integer.MAX_VALUE}));
        refused(value(new int[] {-1}));
        refused(value(new int[] {0}));
        refused(concat(value(new int[] {1000}), element("a"))); // more elements announced than bytes exist
        refused(value(new int[] {65_536, 65_536, 65_536}));
    }

    @Test
    void truncatedOrInconsistentElementsAreRefused() throws IOException {
        refused(concat(value(new int[] {2}), element("ab ")));                       // second element missing
        refused(concat(value(new int[] {1}), new byte[] {0, 0, 0, 9, 'a'}));        // length 9, one byte
        refused(concat(value(new int[] {1}), new byte[] {-1, -1, -1, -2}));         // length -2
        refused(new byte[] {0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 4, 18});                  // header cut short
        refused(new byte[] {0, 0, 0});
        refused(value(new int[] {1, 1, 1, 1, 1, 1, 1}));                            // 7 dimensions
    }
}
