package org.nobody.multitts.cloud;

import static org.junit.Assert.assertEquals;

import org.junit.Test;
import org.nobody.multitts.cloud.ui.BookAssignUiHelper;

/** fix129：按书分组的角色编辑保存时，抽象角色要能被保存且不能丢书名分组。 */
public class Fix129EditGroupSaveTest {

    public static final class FakeRow {
        public String a;
        public String b;
        public String c;
        public String d;

        FakeRow(String a, String b, String c, String d) {
            this.a = a;
            this.b = b;
            this.c = c;
            this.d = d;
        }
    }

    @Test
    public void bookRowKeepsBookPrefixOnSave() {
        FakeRow row = new FakeRow("方龄", "《初唐大地主 精校版》", "讯飞配音·中年男朗霄", "xfpeiyin-zhongnian");
        assertEquals("《初唐大地主 精校版》",
                BookAssignUiHelper.applyEditGroupOnSave(null, row, "男性中年"));
        assertEquals("《初唐大地主 精校版》", row.b);
    }

    @Test
    public void untitledBookRowDropsBookPrefixPickedValue() {
        FakeRow row = new FakeRow("方龄", "《初唐大地主 精校版》", "讯飞配音·中年男朗霄", "xfpeiyin-zhongnian");
        assertEquals("《初唐大地主 精校版》",
                BookAssignUiHelper.applyEditGroupOnSave(null, row, "《初唐大地主 精校版》"));
    }

    @Test
    public void plainRowStoresNormalizedAbstractLabel() {
        FakeRow row = new FakeRow("方龄", "男性青年", "讯飞配音·中年男朗霄", "xfpeiyin-zhongnian");
        assertEquals("男性中年", BookAssignUiHelper.applyEditGroupOnSave(null, row, "👨男性中年"));
    }

    @Test
    public void atomicSelectionForBookRowIsPlainAbstractLabel() {
        FakeRow row = new FakeRow("方龄", "《初唐大地主 精校版》", "讯飞配音·中年男朗霄", "xfpeiyin-zhongnian");
        assertEquals("男性中年", BookAssignUiHelper.getEditGroupSelectionForAtomic(null, row));
    }
}