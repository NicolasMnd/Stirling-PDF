package stirling.software.SPDF.controller.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.multipdf.PDFCloneUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDFieldFactory;

final class SplitPdfFormFieldPreserver {

    private SplitPdfFormFieldPreserver() {}

    private static final class CloneUtility extends PDFCloneUtility {
        private CloneUtility(PDDocument destination) {
            super(destination);
        }
    }

    static void copyAnnotationsForSection(
            PDDocument sourceDoc,
            int pageIndex,
            PDDocument targetDoc,
            PDPage targetPage,
            PDRectangle sectionInSourceCoords,
            float translateX,
            float translateY)
            throws IOException {
        List<PDAnnotation> sourceAnnotations = sourceDoc.getPage(pageIndex).getAnnotations();
        if (sourceAnnotations.isEmpty()) {
            return;
        }

        PDFCloneUtility cloner = new CloneUtility(targetDoc);
        List<PDAnnotation> kept = new ArrayList<>();
        for (PDAnnotation annotation : sourceAnnotations) {
            PDRectangle rect = annotation.getRectangle();
            if (!intersects(rect, sectionInSourceCoords)) {
                continue;
            }

            COSDictionary clonedDict =
                    (COSDictionary) cloner.cloneForNewDocument(annotation.getCOSObject());
            PDAnnotation cloned = PDAnnotation.createAnnotation(clonedDict);
            cloned.setPage(targetPage);
            if (rect != null) {
                cloned.setRectangle(
                        new PDRectangle(
                                rect.getLowerLeftX() + translateX,
                                rect.getLowerLeftY() + translateY,
                                rect.getWidth(),
                                rect.getHeight()));
            }
            kept.add(cloned);
        }
        targetPage.setAnnotations(kept);
    }

    static void rebuildAcroFormFromWidgets(PDDocument doc) throws IOException {
        Set<COSDictionary> keptWidgets = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<COSDictionary> rootFieldDicts = Collections.newSetFromMap(new IdentityHashMap<>());

        for (PDPage page : doc.getPages()) {
            for (PDAnnotation annotation : page.getAnnotations()) {
                if (annotation instanceof PDAnnotationWidget widget) {
                    keptWidgets.add(widget.getCOSObject());
                    COSDictionary rootFieldDict = getRootFieldDictionary(widget);
                    if (rootFieldDict != null) {
                        rootFieldDicts.add(rootFieldDict);
                    }
                }
            }
        }

        if (rootFieldDicts.isEmpty()) {
            return;
        }

        PDAcroForm acroForm = doc.getDocumentCatalog().getAcroForm();
        if (acroForm == null) {
            acroForm = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(acroForm);
        }
        acroForm.setNeedAppearances(true);

        List<PDField> fields = new ArrayList<>(rootFieldDicts.size());
        for (COSDictionary rootFieldDict : rootFieldDicts) {
            PDField field = PDFieldFactory.createField(acroForm, rootFieldDict, null);
            if (field != null) {
                fields.add(field);
            }
        }
        acroForm.setFields(fields);

        for (COSDictionary rootFieldDict : rootFieldDicts) {
            pruneFieldKidsToKeptWidgets(rootFieldDict, keptWidgets);
        }
    }

    private static boolean intersects(PDRectangle rect, PDRectangle section) {
        if (rect == null || section == null) {
            return false;
        }
        float r0x = rect.getLowerLeftX();
        float r0y = rect.getLowerLeftY();
        float r1x = rect.getUpperRightX();
        float r1y = rect.getUpperRightY();

        float s0x = section.getLowerLeftX();
        float s0y = section.getLowerLeftY();
        float s1x = section.getUpperRightX();
        float s1y = section.getUpperRightY();

        return r0x < s1x && r1x > s0x && r0y < s1y && r1y > s0y;
    }

    private static COSDictionary getRootFieldDictionary(PDAnnotationWidget widget) {
        COSBase parentBase = widget.getCOSObject().getDictionaryObject(COSName.PARENT);
        COSDictionary current = parentBase instanceof COSDictionary dict ? dict : null;
        while (current != null) {
            COSBase nextParentBase = current.getDictionaryObject(COSName.PARENT);
            if (nextParentBase instanceof COSDictionary parentDict) {
                current = parentDict;
            } else {
                return current;
            }
        }
        return null;
    }

    private static void pruneFieldKidsToKeptWidgets(
            COSDictionary fieldDict, Set<COSDictionary> keptWidgets) {
        COSBase kidsBase = fieldDict.getDictionaryObject(COSName.KIDS);
        COSArray kids = kidsBase instanceof COSArray arr ? arr : null;
        if (kids == null) {
            return;
        }

        COSArray newKids = new COSArray();
        for (int i = 0; i < kids.size(); i++) {
            COSBase kidEntry = kids.get(i);
            COSBase kidUnwrapped = kidEntry instanceof COSObject obj ? obj.getObject() : kidEntry;
            if (kidUnwrapped instanceof COSDictionary kidDict) {
                COSName subtype = kidDict.getCOSName(COSName.SUBTYPE);
                if (COSName.WIDGET.equals(subtype)) {
                    if (keptWidgets.contains(kidDict)) {
                        newKids.add(kidEntry);
                    }
                } else {
                    pruneFieldKidsToKeptWidgets(kidDict, keptWidgets);
                    newKids.add(kidEntry);
                }
            } else {
                newKids.add(kidEntry);
            }
        }

        fieldDict.setItem(COSName.KIDS, newKids);
    }
}
