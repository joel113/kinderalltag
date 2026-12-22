package de.kinderalltag.data

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import de.kinderalltag.domain.PackingOuting
import de.kinderalltag.domain.PackingTemplate
import de.kinderalltag.text.*
import java.util.UUID
import kotlinx.coroutines.tasks.await

internal const val PACKING_TEMPLATES = "packingTemplates"
internal const val PACKING_OUTINGS = "packingOutings"

internal fun DocumentSnapshot.packingTemplate() =
    PackingTemplate(
            id,
            requiredString("name"),
            strings("items"),
            requireNotNull(getLong("version")),
        )
        .also { it.validate() }

internal fun DocumentSnapshot.packingOuting() =
    PackingOuting(
            id,
            requiredString("name"),
            requiredString("templateName"),
            strings("items"),
            requireNotNull(getLong("startedMillis")),
            strings("checkedItems").toSet(),
            requireNotNull(getBoolean("archived")),
        )
        .also { it.validate() }

private fun DocumentSnapshot.requiredString(field: String) = requireNotNull(getString(field))

private fun DocumentSnapshot.strings(field: String): List<String> =
    (get(field) as List<*>).map { it as String }

internal class PackingLists(
    private val auth: FirebaseAuth,
    private val db: FirebaseFirestore,
    private val state: () -> FamilyState,
) {
    private val household = db.collection("households").document("family")
    private val templates = household.collection(PACKING_TEMPLATES)
    private val outings = household.collection(PACKING_OUTINGS)

    suspend fun saveTemplate(template: PackingTemplate, creating: Boolean) {
        template.validate()
        requireOnline()
        val ref = templates.document(template.id)
        db.runTransaction { transaction ->
                if (!creating) requireCurrentTemplate(transaction.get(ref), template)
                transaction.set(
                    ref,
                    mapOf(
                        "name" to template.name,
                        "items" to template.items,
                        "version" to if (creating) 0L else template.version + 1,
                    ),
                )
            }
            .await()
    }

    suspend fun deleteTemplate(template: PackingTemplate) {
        requireOnline()
        val ref = templates.document(template.id)
        db.runTransaction { transaction ->
                requireCurrentTemplate(transaction.get(ref), template)
                transaction.delete(ref)
            }
            .await()
    }

    fun start(template: PackingTemplate, name: String, onError: (String) -> Unit): String {
        val uid = requireMember()
        val outing = template.start(UUID.randomUUID().toString(), name, System.currentTimeMillis())
        outing.validate()
        outings
            .document(outing.id)
            .set(
                mapOf(
                    "name" to outing.name,
                    "templateName" to outing.templateName,
                    "items" to outing.items,
                    "startedMillis" to outing.startedMillis,
                    "checkedItems" to emptyList<String>(),
                    "archived" to false,
                )
            )
            .addOnFailureListener {
                if (state().uid == uid) onError(text(TextKey.PACKING_START_FAILED))
            }
        return outing.id
    }

    fun setChecked(
        outing: PackingOuting,
        item: String,
        checked: Boolean,
        onError: (String) -> Unit,
    ) {
        val uid = requireMember()
        check(!outing.archived && item in outing.items)
        val change = if (checked) FieldValue.arrayUnion(item) else FieldValue.arrayRemove(item)
        outings.document(outing.id).update("checkedItems", change).addOnFailureListener {
            if (state().uid == uid) onError(text(TextKey.PACKING_CHECK_FAILED))
        }
    }

    suspend fun archive(outing: PackingOuting) {
        requireOnline()
        val ref = outings.document(outing.id)
        db.runTransaction { transaction ->
                val current = transaction.get(ref).packingOuting()
                if (!current.archived) transaction.update(ref, "archived", true)
            }
            .await()
    }

    private fun requireCurrentTemplate(snapshot: DocumentSnapshot, template: PackingTemplate) {
        checkLocalized(snapshot.exists() && snapshot.getLong("version") == template.version) {
            message(TextKey.PACKING_TEMPLATE_CHANGED)
        }
    }

    private fun requireMember(): String {
        val current = state()
        val uid = auth.uid
        checkLocalized(uid != null && current.uid == uid && current.authorized) {
            message(TextKey.PACKING_CHANGE_FAILED)
        }
        return uid
    }

    private fun requireOnline() {
        requireMember()
        val current = state()
        checkLocalized(
            current.loaded && !current.fromCache && !current.pending && current.error == null
        ) {
            message(TextKey.THIS_CHANGE_REQUIRES_A_CURRENT_SERVER_CONNECTION)
        }
    }
}
