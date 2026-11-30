package com.server.service;

import com.server.importing.DocumentHeader;
import com.server.model.Supplier;
import com.server.repository.SupplierRepository;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A purchase bill's supplier found by GSTIN, then mobile, then name, before it's added as new (12 Nov 2026). */
class BillSupplierMatcherTest {

    private static final long SHOP = 7L;
    private static final String DDS_GSTIN = "27AAPFU0939F1ZV";

    private static Supplier supplier(long id, String name, String phone, String gstin) {
        return Supplier.builder().id(id).name(name).phone(phone).gstin(gstin).build();
    }

    private static BillSupplierMatcher matcher(Supplier... all) {
        SupplierRepository repo = mock(SupplierRepository.class);
        when(repo.findByShopId(SHOP)).thenReturn(List.of(all));
        return new BillSupplierMatcher(repo);
    }

    private static DocumentHeader header(String party, String gstin, String mobile) {
        return new DocumentHeader(party, "2289", null, null, null, gstin, mobile, null);
    }

    @Test
    void theSellersGstin_findsTheSupplier_whateverTheBillCallsThem() {
        BillSupplierMatcher m = matcher(supplier(1, "D.D.S. Traders", null, "27aapfu0939f1zv"), supplier(2, "Other", null, null));
        DocumentHeader.SupplierMatch found = m.match(SHOP, header("DDS TRADING CO", DDS_GSTIN, null), null).supplier();
        assertThat(found).isNotNull();
        assertThat(found.id()).isEqualTo(1L);
        assertThat(found.matchedBy()).isEqualTo("GSTIN");
    }

    @Test
    void theSellersMobile_findsTheSupplier_asTypedWithPlus91() {
        BillSupplierMatcher m = matcher(supplier(1, "Sharma", "+91 98765 43210", null), supplier(2, "Gupta", "9988776655", null));
        DocumentHeader.SupplierMatch found = m.match(SHOP, header("Sharma Agencies", null, "9876543210"), null).supplier();
        assertThat(found.id()).isEqualTo(1L);
        assertThat(found.matchedBy()).isEqualTo("MOBILE");
    }

    @Test
    void aTextBill_isSearchedForEveryGstinAndMobile_theBuyersMatchNoSupplier() {
        String text = "DDS TRADERS\nGSTIN: " + DDS_GSTIN + "\nBill To: Giriraj Stores, GSTIN 29ABCDE1234F1Z5, Ph 99887 76655";
        BillSupplierMatcher m = matcher(supplier(1, "D D S", null, DDS_GSTIN), supplier(2, "Gupta", null, null));
        DocumentHeader.SupplierMatch found = m.match(SHOP, header("DDS TRADERS", null, null), text).supplier();
        assertThat(found.id()).isEqualTo(1L);
        assertThat(found.matchedBy()).isEqualTo("GSTIN");
    }

    @Test
    void noGstinOrMobile_theExactName_caseSpacesAndDotsAside() {
        BillSupplierMatcher m = matcher(supplier(1, "D.D.S.  Traders", null, null), supplier(2, "Gupta", null, null));
        DocumentHeader.SupplierMatch found = m.match(SHOP, header("d d s traders", null, null), null).supplier();
        assertThat(found.id()).isEqualTo(1L);
        assertThat(found.matchedBy()).isEqualTo("NAME");
    }

    @Test
    void twoSuppliersWithTheSameGstin_andNoUniqueName_pickNone() {
        BillSupplierMatcher m = matcher(supplier(1, "DDS", null, DDS_GSTIN), supplier(2, "DDS", null, DDS_GSTIN));
        assertThat(m.match(SHOP, header("DDS", DDS_GSTIN, null), null).supplier()).isNull();
    }

    @Test
    void nothingMatches_theHeaderIsAsItWas() {
        BillSupplierMatcher m = matcher(supplier(1, "Gupta", "9988776655", null));
        DocumentHeader h = header("New Supplier", DDS_GSTIN, "9876543210");
        assertThat(m.match(SHOP, h, null)).isSameAs(h);
    }
}
