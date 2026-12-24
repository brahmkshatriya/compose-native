#include "atspi_internal.h"

namespace kld_atspi {

namespace {

std::string utf8_prefix_bytes(const std::string &text, int32_t maximum_bytes) {
    if (maximum_bytes < 0 || static_cast<size_t>(maximum_bytes) >= text.size()) return text;
    size_t end = static_cast<size_t>(maximum_bytes);
    while (end > 0 && (static_cast<unsigned char>(text[end]) & 0xc0u) == 0x80u) --end;
    return text.substr(0, end);
}

std::vector<size_t> utf8_offsets(const std::string &text) {
    std::vector<size_t> offsets;
    for (size_t index = 0; index < text.size(); ++index) {
        if ((static_cast<unsigned char>(text[index]) & 0xc0u) != 0x80u) offsets.push_back(index);
    }
    offsets.push_back(text.size());
    return offsets;
}

std::string utf8_slice(const std::string &text, int32_t start, int32_t end) {
    const auto offsets = utf8_offsets(text);
    const int32_t count = static_cast<int32_t>(offsets.size()) - 1;
    start = std::max(0, std::min(start, count));
    if (end < 0) end = count;
    end = std::max(start, std::min(end, count));
    return text.substr(offsets[start], offsets[end] - offsets[start]);
}

uint32_t utf8_codepoint_at(const std::string &text, int32_t offset) {
    const auto offsets = utf8_offsets(text);
    const int32_t count = static_cast<int32_t>(offsets.size()) - 1;
    if (offset < 0 || offset >= count) return 0;
    const unsigned char *bytes = reinterpret_cast<const unsigned char *>(text.data() + offsets[offset]);
    if (bytes[0] < 0x80) return bytes[0];
    if ((bytes[0] & 0xe0) == 0xc0) return ((bytes[0] & 0x1f) << 6) | (bytes[1] & 0x3f);
    if ((bytes[0] & 0xf0) == 0xe0) return ((bytes[0] & 0x0f) << 12) | ((bytes[1] & 0x3f) << 6) | (bytes[2] & 0x3f);
    if ((bytes[0] & 0xf8) == 0xf0) return ((bytes[0] & 0x07) << 18) | ((bytes[1] & 0x3f) << 12) | ((bytes[2] & 0x3f) << 6) | (bytes[3] & 0x3f);
    return 0xfffd;
}

}  // namespace

DBusMessage *text_range_reply(DBusMessage *message, const std::string &text, int32_t start, int32_t end) {
    DBusMessage *reply = new_reply(message);
    const std::string slice = utf8_slice(text, start, end);
    const char *value = slice.c_str();
    dbus_message_append_args(reply, DBUS_TYPE_STRING, &value, DBUS_TYPE_INT32, &start,
        DBUS_TYPE_INT32, &end, DBUS_TYPE_INVALID);
    return reply;
}

DBusMessage *handle_text(DBusMessage *message, const Object &object) {
    if (!object.node || (object.node->text.empty() && !node_is_editable(*object.node))) return nullptr;
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    const std::string &text = object.node->text;
    if (std::strcmp(member, "GetText") == 0) {
        int32_t start = 0, end = -1;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &start, DBUS_TYPE_INT32, &end, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, error.message ? error.message : "Invalid text range");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        return string_reply(message, utf8_slice(text, start, end));
    }
    if (std::strcmp(member, "GetCharacterAtOffset") == 0) {
        int32_t offset = 0;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &offset, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, error.message ? error.message : "Invalid text offset");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        const int32_t codepoint = static_cast<int32_t>(utf8_codepoint_at(text, offset));
        return basic_reply(message, DBUS_TYPE_INT32, codepoint);
    }
    if (std::strcmp(member, "GetStringAtOffset") == 0 || std::strcmp(member, "GetTextAtOffset") == 0 ||
        std::strcmp(member, "GetTextBeforeOffset") == 0 || std::strcmp(member, "GetTextAfterOffset") == 0) {
        int32_t offset = 0;
        uint32_t granularity = 0;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &offset, DBUS_TYPE_UINT32, &granularity, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, error.message ? error.message : "Invalid text granularity request");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        const int32_t count = static_cast<int32_t>(utf8_offsets(text).size()) - 1;
        int32_t start = 0;
        int32_t end = count;
        if (granularity == 0) { start = std::max(0, std::min(offset, count)); end = std::min(count, start + 1); }
        if (std::strcmp(member, "GetTextBeforeOffset") == 0) { end = std::max(0, std::min(offset, count)); start = std::max(0, end - 1); }
        if (std::strcmp(member, "GetTextAfterOffset") == 0) { start = std::min(count, std::max(0, offset + 1)); end = std::min(count, start + 1); }
        return text_range_reply(message, text, start, end);
    }
    if (std::strcmp(member, "GetNSelections") == 0) {
        const int32_t count = object.node->selection_end > object.node->selection_start ? 1 : 0;
        return basic_reply(message, DBUS_TYPE_INT32, count);
    }
    if (std::strcmp(member, "GetSelection") == 0) {
        int32_t index = 0;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &index, DBUS_TYPE_INVALID) || index != 0) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Selection index is out of range");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        DBusMessage *reply = new_reply(message);
        dbus_message_append_args(reply, DBUS_TYPE_INT32, &object.node->selection_start,
            DBUS_TYPE_INT32, &object.node->selection_end, DBUS_TYPE_INVALID);
        return reply;
    }
    if (std::strcmp(member, "SetCaretOffset") == 0) {
        int32_t offset = 0;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &offset, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid caret offset");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        dbus_bool_t value = invoke_callback(object, object.node->set_selection_action_id,
            0.0, nullptr, offset, offset) != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    if (std::strcmp(member, "AddSelection") == 0 || std::strcmp(member, "SetSelection") == 0) {
        int32_t index = 0, start = 0, end = 0;
        DBusError error;
        dbus_error_init(&error);
        const bool is_set = std::strcmp(member, "SetSelection") == 0;
        const bool parsed = is_set
            ? dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &index,
                DBUS_TYPE_INT32, &start, DBUS_TYPE_INT32, &end, DBUS_TYPE_INVALID)
            : dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &start,
                DBUS_TYPE_INT32, &end, DBUS_TYPE_INVALID);
        if (!parsed || (is_set && index != 0)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid text selection");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        dbus_bool_t value = invoke_callback(object, object.node->set_selection_action_id,
            0.0, nullptr, start, end) != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    if (std::strcmp(member, "RemoveSelection") == 0) {
        int32_t index = 0;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &index, DBUS_TYPE_INVALID) || index != 0) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Selection index is out of range");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        dbus_bool_t value = invoke_callback(object, object.node->set_selection_action_id,
            0.0, nullptr, object.node->selection_end, object.node->selection_end) != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    if (std::strcmp(member, "ScrollSubstringTo") == 0 ||
        std::strcmp(member, "ScrollSubstringToPoint") == 0) {
        dbus_bool_t value = FALSE;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    return nullptr;
}

DBusMessage *handle_editable_text(DBusMessage *message, const Object &object) {
    if (!object.node || !node_is_editable(*object.node)) return nullptr;
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    if (std::strcmp(member, "SetTextContents") == 0) {
        const char *contents = nullptr;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_STRING, &contents, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid replacement text");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        dbus_bool_t value = invoke_callback(object, object.node->set_text_action_id,
            0.0, contents, 0, 0) != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    if (std::strcmp(member, "InsertText") == 0) {
        int32_t position = 0, length = 0;
        const char *contents = nullptr;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &position,
                DBUS_TYPE_STRING, &contents, DBUS_TYPE_INT32, &length, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid inserted text");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        const std::string inserted = utf8_prefix_bytes(safe(contents), length);
        dbus_bool_t value = invoke_callback(object, object.node->insert_text_action_id,
            0.0, inserted.c_str(), position, position) != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    if (std::strcmp(member, "CopyText") == 0 || std::strcmp(member, "CutText") == 0) {
        int32_t start = 0, end = 0;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &start,
                DBUS_TYPE_INT32, &end, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid clipboard text range");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        const int32_t action_id = std::strcmp(member, "CopyText") == 0
            ? object.node->copy_action_id : object.node->cut_action_id;
        const int result = invoke_callback(object, action_id, 0.0, nullptr, start, end);
        if (std::strcmp(member, "CopyText") == 0) return new_reply(message);
        dbus_bool_t value = result != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    if (std::strcmp(member, "DeleteText") == 0) {
        int32_t start = 0, end = 0;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &start,
                DBUS_TYPE_INT32, &end, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid deletion range");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        const auto offsets = utf8_offsets(object.node->text);
        const int32_t count = static_cast<int32_t>(offsets.size()) - 1;
        start = std::max(0, std::min(start, count));
        end = std::max(start, std::min(end, count));
        const std::string replacement = object.node->text.substr(0, offsets[start]) +
            object.node->text.substr(offsets[end]);
        dbus_bool_t value = invoke_callback(object, object.node->set_text_action_id,
            0.0, replacement.c_str(), 0, 0) != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    if (std::strcmp(member, "PasteText") == 0) {
        int32_t position = 0;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &position, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid paste position");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        dbus_bool_t value = invoke_callback(object, object.node->paste_action_id,
            0.0, nullptr, position, position) != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    return nullptr;
}

DBusMessage *handle_image(DBusMessage *message, const Object &object) {
    if (!object.node || object.node->role != role_image) return nullptr;
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    if (std::strcmp(member, "GetImageExtents") == 0 ||
        std::strcmp(member, "GetImagePosition") == 0) {
        uint32_t coord_type = 1;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_UINT32, &coord_type, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid image coordinate type");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        int32_t x, y, width, height;
        object_rect(object, coord_type, x, y, width, height);
        DBusMessage *reply = new_reply(message);
        if (std::strcmp(member, "GetImagePosition") == 0) {
            dbus_message_append_args(reply, DBUS_TYPE_INT32, &x, DBUS_TYPE_INT32, &y, DBUS_TYPE_INVALID);
        } else {
            DBusMessageIter iter, extents;
            dbus_message_iter_init_append(reply, &iter);
            dbus_message_iter_open_container(&iter, DBUS_TYPE_STRUCT, nullptr, &extents);
            dbus_message_iter_append_basic(&extents, DBUS_TYPE_INT32, &x);
            dbus_message_iter_append_basic(&extents, DBUS_TYPE_INT32, &y);
            dbus_message_iter_append_basic(&extents, DBUS_TYPE_INT32, &width);
            dbus_message_iter_append_basic(&extents, DBUS_TYPE_INT32, &height);
            dbus_message_iter_close_container(&iter, &extents);
        }
        return reply;
    }
    if (std::strcmp(member, "GetImageSize") == 0) {
        int32_t x, y, width, height;
        object_rect(object, 1, x, y, width, height);
        DBusMessage *reply = new_reply(message);
        dbus_message_append_args(reply, DBUS_TYPE_INT32, &width,
            DBUS_TYPE_INT32, &height, DBUS_TYPE_INVALID);
        return reply;
    }
    return nullptr;
}

DBusMessage *handle_selection(DBusMessage *message, const Object &object) {
    if (!supports_selection(object)) return nullptr;
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    if (std::strcmp(member, "GetSelectedChild") == 0) {
        int32_t index = -1;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &index, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid selected-child index");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        const auto selected = selected_children(object);
        return reference_reply(message,
            index >= 0 && static_cast<size_t>(index) < selected.size() ? selected[index] : Object{});
    }
    if (std::strcmp(member, "SelectAll") == 0 || std::strcmp(member, "ClearSelection") == 0) {
        dbus_bool_t value = FALSE;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    if (std::strcmp(member, "SelectChild") == 0 || std::strcmp(member, "DeselectChild") == 0 ||
        std::strcmp(member, "DeselectSelectedChild") == 0 ||
        std::strcmp(member, "IsChildSelected") == 0) {
        int32_t index = -1;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &index, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid selection child index");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        const auto children = object_children(object);
        Object child;
        if (std::strcmp(member, "DeselectSelectedChild") == 0) {
            const auto selected = selected_children(object);
            if (index >= 0 && static_cast<size_t>(index) < selected.size()) child = selected[index];
        } else if (index >= 0 && static_cast<size_t>(index) < children.size()) {
            child = children[index];
        }
        if (!child.node) return basic_reply(message, DBUS_TYPE_BOOLEAN, FALSE);
        const bool selected = node_has_state(*child.node, state_selected);
        if (std::strcmp(member, "IsChildSelected") == 0) {
            return basic_reply(message, DBUS_TYPE_BOOLEAN, selected ? TRUE : FALSE);
        }
        const bool wants_selected = std::strcmp(member, "SelectChild") == 0;
        if (selected == wants_selected) return basic_reply(message, DBUS_TYPE_BOOLEAN, TRUE);
        const Action *click = action_named(*child.node, "click");
        dbus_bool_t value = click && invoke_callback(child, click->callback_id) != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    return nullptr;
}

DBusMessage *handle_table(DBusMessage *message, const Object &object) {
    if (!object.node || !object.node->has_collection) return nullptr;
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    if (std::strcmp(member, "GetAccessibleAt") == 0 || std::strcmp(member, "GetIndexAt") == 0 ||
        std::strcmp(member, "GetRowExtentAt") == 0 || std::strcmp(member, "GetColumnExtentAt") == 0 ||
        std::strcmp(member, "IsSelected") == 0) {
        int32_t row = -1, column = -1;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &row,
                DBUS_TYPE_INT32, &column, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid table position");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        const Object cell = table_cell_at(object, row, column);
        if (std::strcmp(member, "GetAccessibleAt") == 0) return reference_reply(message, cell);
        if (std::strcmp(member, "GetIndexAt") == 0) {
            return basic_reply(message, DBUS_TYPE_INT32, table_cell_index_at(object, row, column));
        }
        if (std::strcmp(member, "GetRowExtentAt") == 0) {
            return basic_reply(message, DBUS_TYPE_INT32, cell.node ? cell.node->row_span : 0);
        }
        if (std::strcmp(member, "GetColumnExtentAt") == 0) {
            return basic_reply(message, DBUS_TYPE_INT32, cell.node ? cell.node->column_span : 0);
        }
        return basic_reply(message, DBUS_TYPE_BOOLEAN,
            cell.node && node_has_state(*cell.node, state_selected) ? TRUE : FALSE);
    }
    if (std::strcmp(member, "GetRowAtIndex") == 0 ||
        std::strcmp(member, "GetColumnAtIndex") == 0) {
        int32_t index = -1;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &index, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid table child index");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        const auto children = object_children(object);
        const Node *cell = index >= 0 && static_cast<size_t>(index) < children.size()
            ? children[index].node : nullptr;
        const int32_t value = !cell || !cell->has_collection_item ? -1 :
            (std::strcmp(member, "GetRowAtIndex") == 0 ? cell->row_index : cell->column_index);
        return basic_reply(message, DBUS_TYPE_INT32, value);
    }
    if (std::strcmp(member, "GetRowDescription") == 0 ||
        std::strcmp(member, "GetColumnDescription") == 0) {
        return string_reply(message, "");
    }
    if (std::strcmp(member, "GetRowHeader") == 0 ||
        std::strcmp(member, "GetColumnHeader") == 0) {
        return reference_reply(message, {});
    }
    if (std::strcmp(member, "GetSelectedRows") == 0 ||
        std::strcmp(member, "GetSelectedColumns") == 0) {
        DBusMessage *reply = new_reply(message);
        DBusMessageIter iter;
        dbus_message_iter_init_append(reply, &iter);
        append_int_array(&iter, {});
        return reply;
    }
    if (std::strcmp(member, "IsRowSelected") == 0 ||
        std::strcmp(member, "IsColumnSelected") == 0 ||
        std::strcmp(member, "AddRowSelection") == 0 ||
        std::strcmp(member, "AddColumnSelection") == 0 ||
        std::strcmp(member, "RemoveRowSelection") == 0 ||
        std::strcmp(member, "RemoveColumnSelection") == 0) {
        dbus_bool_t value = FALSE;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    if (std::strcmp(member, "GetRowColumnExtentsAtIndex") == 0) {
        int32_t index = -1;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &index, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid table child index");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        const auto children = object_children(object);
        const Node *cell = index >= 0 && static_cast<size_t>(index) < children.size()
            ? children[index].node : nullptr;
        dbus_bool_t valid = cell && cell->has_collection_item;
        int32_t row = valid ? cell->row_index : -1;
        int32_t column = valid ? cell->column_index : -1;
        int32_t row_span = valid ? cell->row_span : 0;
        int32_t column_span = valid ? cell->column_span : 0;
        dbus_bool_t selected = valid && node_has_state(*cell, state_selected);
        DBusMessage *reply = new_reply(message);
        dbus_message_append_args(reply, DBUS_TYPE_BOOLEAN, &valid, DBUS_TYPE_INT32, &row,
            DBUS_TYPE_INT32, &column, DBUS_TYPE_INT32, &row_span,
            DBUS_TYPE_INT32, &column_span, DBUS_TYPE_BOOLEAN, &selected, DBUS_TYPE_INVALID);
        return reply;
    }
    return nullptr;
}

DBusMessage *handle_table_cell(DBusMessage *message, const Object &object) {
    if (!object.node || !object.node->has_collection_item) return nullptr;
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    if (std::strcmp(member, "GetRowColumnSpan") == 0) {
        dbus_bool_t valid = TRUE;
        DBusMessage *reply = new_reply(message);
        dbus_message_append_args(reply, DBUS_TYPE_BOOLEAN, &valid,
            DBUS_TYPE_INT32, &object.node->row_index,
            DBUS_TYPE_INT32, &object.node->column_index,
            DBUS_TYPE_INT32, &object.node->row_span,
            DBUS_TYPE_INT32, &object.node->column_span,
            DBUS_TYPE_INVALID);
        return reply;
    }
    if (std::strcmp(member, "GetColumnHeaderCells") == 0 ||
        std::strcmp(member, "GetRowHeaderCells") == 0) {
        DBusMessage *reply = new_reply(message);
        DBusMessageIter iter;
        dbus_message_iter_init_append(reply, &iter);
        append_object_array(&iter, {});
        return reply;
    }
    return nullptr;
}

DBusMessage *handle_value(DBusMessage *message, const Object &object) {
    if (!object.node || !object.node->has_value) return nullptr;
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    if (std::strcmp(member, "SetCurrentValue") == 0) {
        double value = 0.0;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_DOUBLE, &value, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(
                message,
                DBUS_ERROR_INVALID_ARGS,
                error.message ? error.message : "Invalid value"
            );
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
        const int result = object.window->callback && object.node->value_action_id >= 0
            ? object.window->callback(
                object.window->callback_context,
                object.node->id,
                object.node->value_action_id,
                value,
                nullptr,
                0,
                0
            )
            : 0;
        if (result) object.node->current = value;
        dbus_bool_t accepted = result != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, accepted);
    }
    return nullptr;
}

DBusMessage *handle_application(DBusMessage *message, const Object &object) {
    if (object.kind != ObjectKind::Application) return nullptr;
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    if (std::strcmp(member, "GetLocale") == 0) {
        uint32_t type = 0;
        DBusError error;
        dbus_error_init(&error);
        dbus_message_get_args(message, &error, DBUS_TYPE_UINT32, &type, DBUS_TYPE_INVALID);
        dbus_error_free(&error);
        return string_reply(message, (std::setlocale(LC_ALL, nullptr) ? std::setlocale(LC_ALL, nullptr) : "C"));
    }
    if (std::strcmp(member, "GetApplicationBusAddress") == 0) {
        return string_reply(message, accessibility_bus_address);
    }
    return nullptr;
}


}  // namespace kld_atspi
