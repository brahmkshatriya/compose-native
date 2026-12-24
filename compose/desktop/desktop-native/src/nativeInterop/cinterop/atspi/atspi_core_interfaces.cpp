#include "atspi_internal.h"

namespace kld_atspi {

void append_property_entry(
    DBusMessageIter *dictionary,
    const char *name,
    const char *signature,
    const std::function<void(DBusMessageIter *)> &append
) {
    DBusMessageIter entry;
    DBusMessageIter variant;
    dbus_message_iter_open_container(dictionary, DBUS_TYPE_DICT_ENTRY, nullptr, &entry);
    dbus_message_iter_append_basic(&entry, DBUS_TYPE_STRING, &name);
    dbus_message_iter_open_container(&entry, DBUS_TYPE_VARIANT, signature, &variant);
    append(&variant);
    dbus_message_iter_close_container(&entry, &variant);
    dbus_message_iter_close_container(dictionary, &entry);
}

bool append_property(DBusMessageIter *variant, const Object &object, const std::string &interface_name, const std::string &property) {
    if (interface_name == accessible_interface) {
        if (property == "version") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
        if (property == "Name" || property == "Description" || property == "Locale" ||
            property == "AccessibleId" || property == "HelpText") {
            std::string value;
            if (property == "Name") value = object_name(object);
            else if (property == "Description") value = object_description(object);
            else if (property == "Locale") value = (std::setlocale(LC_MESSAGES, nullptr) ? std::setlocale(LC_MESSAGES, nullptr) : "C");
            else if (property == "AccessibleId") value = object_accessible_id(object);
            const char *text = value.c_str();
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_STRING, &text);
        }
        if (property == "Parent") {
            if (object.kind == ObjectKind::Application) {
                append_reference(variant, registry_service, root_path);
            } else {
                append_object_reference(variant, object_parent(object));
            }
            return true;
        }
        if (property == "ChildCount") {
            int32_t value = static_cast<int32_t>(object_children(object).size());
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_INT32, &value);
        }
    } else if (interface_name == application_interface && object.kind == ObjectKind::Application) {
        if (property == "version" || property == "InterfaceVersion") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
        if (property == "ToolkitName" || property == "ToolkitVersion" || property == "AtspiVersion" || property == "Version") {
            const char *value = property == "ToolkitName" ? "Compose" : property == "AtspiVersion" ? "2.1" : "1";
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_STRING, &value);
        }
        if (property == "Id") {
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_INT32, &application_id);
        }
    } else if (interface_name == component_interface &&
               (object.kind == ObjectKind::Window || object.kind == ObjectKind::Node)) {
        if (property == "version") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
    } else if (interface_name == action_interface && object.node) {
        if (property == "version") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
        if (property == "NActions") {
            int32_t value = static_cast<int32_t>(object.node->actions.size());
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_INT32, &value);
        }
    } else if (interface_name == text_interface && object.node && (!object.node->text.empty() || node_is_editable(*object.node))) {
        if (property == "version") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
        if (property == "CharacterCount" || property == "CaretOffset") {
            int32_t value = property == "CaretOffset" ? object.node->selection_end : 0;
            if (property == "CharacterCount") {
                for (unsigned char byte : object.node->text) if ((byte & 0xc0u) != 0x80u) ++value;
            }
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_INT32, &value);
        }
    } else if (interface_name == editable_text_interface && object.node && node_is_editable(*object.node)) {
        if (property == "version") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
    } else if (interface_name == image_interface && object.node && object.node->role == role_image) {
        if (property == "version") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
        if (property == "ImageDescription" || property == "ImageLocale") {
            const std::string value = property == "ImageDescription"
                ? (object.node->description.empty() ? object.node->name : object.node->description)
                : (std::setlocale(LC_MESSAGES, nullptr) ? std::setlocale(LC_MESSAGES, nullptr) : "C");
            const char *text = value.c_str();
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_STRING, &text);
        }
    } else if (interface_name == selection_interface && supports_selection(object)) {
        if (property == "version") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
        if (property == "NSelectedChildren") {
            int32_t value = static_cast<int32_t>(selected_children(object).size());
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_INT32, &value);
        }
    } else if (interface_name == table_interface && object.node && object.node->has_collection) {
        if (property == "version") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
        if (property == "NRows" || property == "NColumns" ||
            property == "NSelectedRows" || property == "NSelectedColumns") {
            int32_t value = property == "NRows" ? object.node->row_count :
                property == "NColumns" ? object.node->column_count : 0;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_INT32, &value);
        }
        if (property == "Caption" || property == "Summary") {
            append_object_reference(variant, {});
            return true;
        }
    } else if (interface_name == table_cell_interface && object.node && object.node->has_collection_item) {
        if (property == "version") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
        if (property == "ColumnSpan" || property == "RowSpan") {
            int32_t value = property == "ColumnSpan" ? object.node->column_span : object.node->row_span;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_INT32, &value);
        }
        if (property == "Position") {
            DBusMessageIter position;
            dbus_message_iter_open_container(variant, DBUS_TYPE_STRUCT, nullptr, &position);
            dbus_message_iter_append_basic(&position, DBUS_TYPE_INT32, &object.node->row_index);
            dbus_message_iter_append_basic(&position, DBUS_TYPE_INT32, &object.node->column_index);
            dbus_message_iter_close_container(variant, &position);
            return true;
        }
        if (property == "Table") {
            append_object_reference(variant, table_for_cell(object));
            return true;
        }
    } else if (interface_name == value_interface && object.node && object.node->has_value) {
        if (property == "version") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
        if (property == "MinimumValue" || property == "MaximumValue" || property == "MinimumIncrement" || property == "CurrentValue") {
            double value = property == "MinimumValue" ? object.node->minimum :
                           property == "MaximumValue" ? object.node->maximum :
                           property == "MinimumIncrement" ? object.node->increment : object.node->current;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_DOUBLE, &value);
        }
        if (property == "Text") {
            const std::string value = object.node->text.empty() ? std::to_string(object.node->current) : object.node->text;
            const char *text = value.c_str();
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_STRING, &text);
        }
    } else if (interface_name == cache_interface && object.kind == ObjectKind::Missing) {
        if (property == "version") {
            uint32_t value = interface_version;
            return dbus_message_iter_append_basic(variant, DBUS_TYPE_UINT32, &value);
        }
    }
    return false;
}

const char *property_signature(const Object &object, const std::string &interface_name, const std::string &property) {
    if (interface_name == accessible_interface) {
        if (property == "version") return "u";
        if (property == "Parent") return "(so)";
        if (property == "ChildCount") return "i";
        if (property == "Name" || property == "Description" || property == "Locale" ||
            property == "AccessibleId" || property == "HelpText") return "s";
    }
    if (interface_name == application_interface && object.kind == ObjectKind::Application) {
        if (property == "version" || property == "InterfaceVersion") return "u";
        if (property == "Id") return "i";
        if (property == "ToolkitName" || property == "ToolkitVersion" || property == "AtspiVersion" || property == "Version") return "s";
    }
    if (interface_name == component_interface && property == "version") return "u";
    if (interface_name == action_interface) {
        if (property == "version") return "u";
        if (property == "NActions") return "i";
    }
    if (interface_name == text_interface) {
        if (property == "version") return "u";
        if (property == "CharacterCount" || property == "CaretOffset") return "i";
    }
    if (interface_name == editable_text_interface && property == "version") return "u";
    if (interface_name == image_interface) {
        if (property == "version") return "u";
        if (property == "ImageDescription" || property == "ImageLocale") return "s";
    }
    if (interface_name == selection_interface) {
        if (property == "version") return "u";
        if (property == "NSelectedChildren") return "i";
    }
    if (interface_name == table_interface) {
        if (property == "version") return "u";
        if (property == "NRows" || property == "NColumns" ||
            property == "NSelectedRows" || property == "NSelectedColumns") return "i";
        if (property == "Caption" || property == "Summary") return "(so)";
    }
    if (interface_name == table_cell_interface) {
        if (property == "version") return "u";
        if (property == "ColumnSpan" || property == "RowSpan") return "i";
        if (property == "Position") return "(ii)";
        if (property == "Table") return "(so)";
    }
    if (interface_name == value_interface) {
        if (property == "version") return "u";
        if (property == "Text") return "s";
        if (property == "MinimumValue" || property == "MaximumValue" || property == "MinimumIncrement" || property == "CurrentValue") return "d";
    }
    if (interface_name == cache_interface && property == "version") return "u";
    return nullptr;
}

DBusMessage *handle_properties(DBusMessage *message, const Object &object) {
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    if (std::strcmp(member, "Get") == 0) {
        DBusError error;
        dbus_error_init(&error);
        const char *interface_name = nullptr;
        const char *property_name = nullptr;
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_STRING, &interface_name,
                                   DBUS_TYPE_STRING, &property_name, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, error.message ? error.message : "Invalid property request");
            dbus_error_free(&error);
            return reply;
        }
        const std::string iface = safe(interface_name);
        const std::string property = safe(property_name);
        const char *signature = property_signature(object, iface, property);
        if (!signature) {
            dbus_error_free(&error);
            return new_error(message, DBUS_ERROR_UNKNOWN_PROPERTY, "Unknown AT-SPI property");
        }
        DBusMessage *reply = new_reply(message);
        DBusMessageIter iter;
        DBusMessageIter variant;
        dbus_message_iter_init_append(reply, &iter);
        dbus_message_iter_open_container(&iter, DBUS_TYPE_VARIANT, signature, &variant);
        if (!append_property(&variant, object, iface, property)) {
            dbus_message_unref(reply);
            dbus_error_free(&error);
            return new_error(message, DBUS_ERROR_UNKNOWN_PROPERTY, "Unavailable AT-SPI property");
        }
        dbus_message_iter_close_container(&iter, &variant);
        dbus_error_free(&error);
        return reply;
    }
    if (std::strcmp(member, "Set") == 0) {
        DBusMessageIter iter;
        if (!dbus_message_iter_init(message, &iter) || dbus_message_iter_get_arg_type(&iter) != DBUS_TYPE_STRING) {
            return new_error(message, DBUS_ERROR_INVALID_ARGS, "Invalid property assignment");
        }
        const char *iface_value = nullptr;
        dbus_message_iter_get_basic(&iter, &iface_value);
        dbus_message_iter_next(&iter);
        const char *property_value = nullptr;
        dbus_message_iter_get_basic(&iter, &property_value);
        dbus_message_iter_next(&iter);
        if (dbus_message_iter_get_arg_type(&iter) != DBUS_TYPE_VARIANT) {
            return new_error(message, DBUS_ERROR_INVALID_ARGS, "Property value must be a variant");
        }
        DBusMessageIter variant;
        dbus_message_iter_recurse(&iter, &variant);
        const std::string iface = safe(iface_value);
        const std::string property = safe(property_value);
        if (iface == application_interface && property == "Id" && object.kind == ObjectKind::Application &&
            dbus_message_iter_get_arg_type(&variant) == DBUS_TYPE_INT32) {
            dbus_message_iter_get_basic(&variant, &application_id);
            return new_reply(message);
        }
        if (iface == value_interface && property == "CurrentValue" && object.node && object.node->has_value &&
            dbus_message_iter_get_arg_type(&variant) == DBUS_TYPE_DOUBLE) {
            double value = 0.0;
            dbus_message_iter_get_basic(&variant, &value);
            const int result = object.window->callback && object.node->value_action_id >= 0
                ? object.window->callback(object.window->callback_context, object.node->id,
                    object.node->value_action_id, value, nullptr, 0, 0)
                : 0;
            if (result) object.node->current = value;
            return new_reply(message);
        }
        return new_error(message, DBUS_ERROR_PROPERTY_READ_ONLY, "AT-SPI property is read-only");
    }
    if (std::strcmp(member, "GetAll") == 0) {
        const char *interface_name = nullptr;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_STRING, &interface_name, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, error.message ? error.message : "Invalid GetAll request");
            dbus_error_free(&error);
            return reply;
        }
        const std::string iface = safe(interface_name);
        DBusMessage *reply = new_reply(message);
        DBusMessageIter iter;
        DBusMessageIter dictionary;
        dbus_message_iter_init_append(reply, &iter);
        dbus_message_iter_open_container(&iter, DBUS_TYPE_ARRAY, "{sv}", &dictionary);
        const std::vector<std::string> candidates = {
            "version", "Name", "Description", "Parent", "ChildCount", "Locale", "AccessibleId", "HelpText",
            "ToolkitName", "ToolkitVersion", "AtspiVersion", "InterfaceVersion", "Id", "NActions",
            "CharacterCount", "CaretOffset", "ImageDescription", "ImageLocale", "NSelectedChildren",
            "NRows", "NColumns", "Caption", "Summary", "NSelectedRows", "NSelectedColumns",
            "ColumnSpan", "Position", "RowSpan", "Table", "MinimumValue", "MaximumValue",
            "MinimumIncrement", "CurrentValue", "Text"
        };
        for (const std::string &property : candidates) {
            const char *signature = property_signature(object, iface, property);
            if (!signature) continue;
            append_property_entry(&dictionary, property.c_str(), signature, [&](DBusMessageIter *variant) {
                append_property(variant, object, iface, property);
            });
        }
        dbus_message_iter_close_container(&iter, &dictionary);
        dbus_error_free(&error);
        return reply;
    }
    return nullptr;
}

DBusMessage *handle_accessible(DBusMessage *message, const Object &object) {
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    if (std::strcmp(member, "GetChildAtIndex") == 0) {
        int32_t index = -1;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &index, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, error.message ? error.message : "Invalid child index");
            dbus_error_free(&error);
            return reply;
        }
        const auto children = object_children(object);
        dbus_error_free(&error);
        if (index < 0 || static_cast<size_t>(index) >= children.size()) return reference_reply(message, {});
        return reference_reply(message, children[index]);
    }
    if (std::strcmp(member, "GetChildren") == 0) {
        DBusMessage *reply = new_reply(message);
        DBusMessageIter iter;
        DBusMessageIter array;
        dbus_message_iter_init_append(reply, &iter);
        dbus_message_iter_open_container(&iter, DBUS_TYPE_ARRAY, "(so)", &array);
        for (const Object &child : object_children(object)) append_object_reference(&array, child);
        dbus_message_iter_close_container(&iter, &array);
        return reply;
    }
    if (std::strcmp(member, "GetIndexInParent") == 0) {
        return basic_reply(message, DBUS_TYPE_INT32, object_index_in_parent(object));
    }
    if (std::strcmp(member, "GetRelationSet") == 0) {
        DBusMessage *reply = new_reply(message);
        DBusMessageIter iter;
        dbus_message_iter_init_append(reply, &iter);
        append_empty_relations(&iter);
        return reply;
    }
    if (std::strcmp(member, "GetRole") == 0) {
        return basic_reply(message, DBUS_TYPE_UINT32, object_role(object));
    }
    if (std::strcmp(member, "GetRoleName") == 0 || std::strcmp(member, "GetLocalizedRoleName") == 0) {
        return string_reply(message, role_name(object_role(object)));
    }
    if (std::strcmp(member, "GetState") == 0) {
        DBusMessage *reply = new_reply(message);
        DBusMessageIter iter;
        dbus_message_iter_init_append(reply, &iter);
        append_state_array(&iter, object_states(object));
        return reply;
    }
    if (std::strcmp(member, "GetAttributes") == 0) {
        DBusMessage *reply = new_reply(message);
        DBusMessageIter iter;
        dbus_message_iter_init_append(reply, &iter);
        append_attributes(&iter, object);
        return reply;
    }
    if (std::strcmp(member, "GetApplication") == 0) {
        return reference_reply(message, {ObjectKind::Application, nullptr, nullptr});
    }
    if (std::strcmp(member, "GetInterfaces") == 0) {
        DBusMessage *reply = new_reply(message);
        DBusMessageIter iter;
        dbus_message_iter_init_append(reply, &iter);
        append_string_array(&iter, object_interfaces(object));
        return reply;
    }
    return nullptr;
}

void object_rect(const Object &object, int coord_type, int32_t &x, int32_t &y, int32_t &width, int32_t &height) {
    x = y = 0;
    width = height = 0;
    if (object.kind == ObjectKind::Window && object.window) {
        width = object.window->width;
        height = object.window->height;
        if (coord_type == 0) { x = object.window->screen_x; y = object.window->screen_y; }
    } else if (object.kind == ObjectKind::Node && object.window && object.node) {
        x = object.node->x;
        y = object.node->y;
        width = object.node->width;
        height = object.node->height;
        if (coord_type == 0) { x += object.window->screen_x; y += object.window->screen_y; }
        if (coord_type == 2) {
            const Object parent = object_parent(object);
            int32_t px = 0, py = 0, pw = 0, ph = 0;
            object_rect(parent, 1, px, py, pw, ph);
            x -= px;
            y -= py;
        }
    }
}

Object accessible_at_point(Window *window, int32_t x, int32_t y) {
    if (!window) return {};
    Object best{ObjectKind::Window, window, nullptr};
    for (auto &[id, node] : window->nodes) {
        if (x >= node.x && y >= node.y && x < node.x + node.width && y < node.y + node.height) {
            best = {ObjectKind::Node, window, &node};
        }
    }
    return best;
}

DBusMessage *handle_component(DBusMessage *message, const Object &object) {
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    if (std::strcmp(member, "Contains") == 0 || std::strcmp(member, "GetAccessibleAtPoint") == 0) {
        int32_t x = 0, y = 0;
        uint32_t coord_type = 1;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &x, DBUS_TYPE_INT32, &y,
                                   DBUS_TYPE_UINT32, &coord_type, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, error.message ? error.message : "Invalid point");
            dbus_error_free(&error);
            return reply;
        }
        int32_t rx, ry, width, height;
        object_rect(object, coord_type, rx, ry, width, height);
        const dbus_bool_t contains = x >= rx && y >= ry && x < rx + width && y < ry + height;
        dbus_error_free(&error);
        if (std::strcmp(member, "Contains") == 0) return basic_reply(message, DBUS_TYPE_BOOLEAN, contains);
        if (!contains) return reference_reply(message, {});
        int32_t window_x = x;
        int32_t window_y = y;
        if (coord_type == 0 && object.window) { window_x -= object.window->screen_x; window_y -= object.window->screen_y; }
        return reference_reply(message, accessible_at_point(object.window, window_x, window_y));
    }
    if (std::strcmp(member, "GetExtents") == 0 || std::strcmp(member, "GetPosition") == 0) {
        uint32_t coord_type = 1;
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_UINT32, &coord_type, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, error.message ? error.message : "Invalid coordinate type");
            dbus_error_free(&error);
            return reply;
        }
        int32_t x, y, width, height;
        object_rect(object, coord_type, x, y, width, height);
        dbus_error_free(&error);
        DBusMessage *reply = new_reply(message);
        if (std::strcmp(member, "GetExtents") == 0) {
            DBusMessageIter iter;
            DBusMessageIter rectangle;
            dbus_message_iter_init_append(reply, &iter);
            dbus_message_iter_open_container(&iter, DBUS_TYPE_STRUCT, nullptr, &rectangle);
            dbus_message_iter_append_basic(&rectangle, DBUS_TYPE_INT32, &x);
            dbus_message_iter_append_basic(&rectangle, DBUS_TYPE_INT32, &y);
            dbus_message_iter_append_basic(&rectangle, DBUS_TYPE_INT32, &width);
            dbus_message_iter_append_basic(&rectangle, DBUS_TYPE_INT32, &height);
            dbus_message_iter_close_container(&iter, &rectangle);
        } else {
            dbus_message_append_args(reply, DBUS_TYPE_INT32, &x, DBUS_TYPE_INT32, &y, DBUS_TYPE_INVALID);
        }
        return reply;
    }
    if (std::strcmp(member, "GetSize") == 0) {
        int32_t x, y, width, height;
        object_rect(object, 1, x, y, width, height);
        DBusMessage *reply = new_reply(message);
        dbus_message_append_args(reply, DBUS_TYPE_INT32, &width, DBUS_TYPE_INT32, &height, DBUS_TYPE_INVALID);
        return reply;
    }
    if (std::strcmp(member, "GetLayer") == 0) {
        uint32_t layer = object.kind == ObjectKind::Window ? 7u : 3u;
        return basic_reply(message, DBUS_TYPE_UINT32, layer);
    }
    if (std::strcmp(member, "GetMDIZOrder") == 0) {
        int16_t order = 0;
        return basic_reply(message, DBUS_TYPE_INT16, order);
    }
    if (std::strcmp(member, "GrabFocus") == 0) {
        int result = 0;
        if (object.node && object.window->callback) {
            for (const Action &action : object.node->actions) {
                if (action.name == "focus") {
                    result = object.window->callback(object.window->callback_context, object.node->id,
                        action.callback_id, 0.0, nullptr, 0, 0);
                    break;
                }
            }
        }
        dbus_bool_t value = result != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    if (std::strcmp(member, "GetAlpha") == 0) {
        double alpha = 1.0;
        return basic_reply(message, DBUS_TYPE_DOUBLE, alpha);
    }
    if (std::strcmp(member, "SetExtents") == 0 || std::strcmp(member, "SetPosition") == 0 ||
        std::strcmp(member, "SetSize") == 0 || std::strcmp(member, "ScrollTo") == 0 ||
        std::strcmp(member, "ScrollToPoint") == 0) {
        dbus_bool_t value = FALSE;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    return nullptr;
}

const Action *action_at(const Object &object, int32_t index) {
    if (!object.node || index < 0 || static_cast<size_t>(index) >= object.node->actions.size()) return nullptr;
    return &object.node->actions[index];
}

DBusMessage *handle_action(DBusMessage *message, const Object &object) {
    if (!object.node) return nullptr;
    const char *member = dbus_message_get_member(message);
    if (!member) return nullptr;
    int32_t index = -1;
    if (std::strcmp(member, "GetDescription") == 0 || std::strcmp(member, "GetName") == 0 ||
        std::strcmp(member, "GetLocalizedName") == 0 || std::strcmp(member, "GetKeyBinding") == 0 ||
        std::strcmp(member, "DoAction") == 0) {
        DBusError error;
        dbus_error_init(&error);
        if (!dbus_message_get_args(message, &error, DBUS_TYPE_INT32, &index, DBUS_TYPE_INVALID)) {
            DBusMessage *reply = new_error(message, DBUS_ERROR_INVALID_ARGS, error.message ? error.message : "Invalid action index");
            dbus_error_free(&error);
            return reply;
        }
        dbus_error_free(&error);
    }
    const Action *action = action_at(object, index);
    if (!action) return new_error(message, DBUS_ERROR_INVALID_ARGS, "Action index is out of range");
    if (std::strcmp(member, "GetDescription") == 0) return string_reply(message, action->description);
    if (std::strcmp(member, "GetName") == 0 || std::strcmp(member, "GetLocalizedName") == 0) return string_reply(message, action->name);
    if (std::strcmp(member, "GetKeyBinding") == 0) return string_reply(message, action->key_binding);
    if (std::strcmp(member, "DoAction") == 0) {
        const int result = object.window->callback
            ? object.window->callback(object.window->callback_context, object.node->id,
                action->callback_id, 0.0, nullptr, 0, 0)
            : 0;
        dbus_bool_t value = result != 0;
        return basic_reply(message, DBUS_TYPE_BOOLEAN, value);
    }
    return nullptr;
}

}  // namespace kld_atspi
