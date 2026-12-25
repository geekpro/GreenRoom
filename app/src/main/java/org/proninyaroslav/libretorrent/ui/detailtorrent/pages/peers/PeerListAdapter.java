/*
 * Copyright (C) 2016-2025 Yaroslav Pronin <proninyaroslav@mail.ru>
 *
 * This file is part of LibreTorrent.
 *
 * LibreTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LibreTorrent is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LibreTorrent.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.proninyaroslav.libretorrent.ui.detailtorrent.pages.peers;

import android.content.Context;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import org.proninyaroslav.libretorrent.R;
import org.proninyaroslav.libretorrent.core.model.data.PeerInfo;
import org.proninyaroslav.libretorrent.databinding.ItemPeersListBinding;
import org.proninyaroslav.libretorrent.ui.Selectable;

import java.util.Collections;
import java.util.List;

public class PeerListAdapter extends ListAdapter<PeerItem, PeerListAdapter.ViewHolder> implements Selectable<PeerItem> {
    private final ClickListener listener;

    public PeerListAdapter(ClickListener listener) {
        super(diffCallback);

        this.listener = listener;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        var inflater = LayoutInflater.from(parent.getContext());
        var binding = ItemPeersListBinding.inflate(inflater, parent, false);

        return new ViewHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        holder.bind(getItem(position), listener);
    }

    @Override
    public void submitList(@Nullable List<PeerItem> list) {
        if (list != null) {
            Collections.sort(list);
        }

        super.submitList(list);
    }

    @Override
    public PeerItem getItemKey(int position) {
        if (position < 0 || position >= getCurrentList().size()) {
            return null;
        }

        return getItem(position);
    }

    @Override
    public int getItemPosition(PeerItem key) {
        return getCurrentList().indexOf(key);
    }

    private static final DiffUtil.ItemCallback<PeerItem> diffCallback = new DiffUtil.ItemCallback<>() {
        @Override
        public boolean areContentsTheSame(@NonNull PeerItem oldItem,
                                          @NonNull PeerItem newItem) {
            return oldItem.equalsContent(newItem);
        }

        @Override
        public boolean areItemsTheSame(@NonNull PeerItem oldItem,
                                       @NonNull PeerItem newItem) {
            return oldItem.equals(newItem);
        }
    };

    public interface ClickListener {
        boolean onItemLongClick(@NonNull PeerItem item);
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {
        private final ItemPeersListBinding binding;
        private final ColorStateList securityColor;

        public ViewHolder(ItemPeersListBinding binding) {
            super(binding.getRoot());

            this.binding = binding;
            securityColor = binding.security.getTextColors();
        }

        void bind(PeerItem item, ClickListener listener) {
            Context context = itemView.getContext();

            itemView.setOnLongClickListener((v) -> {
                if (listener == null) {
                    return false;
                }

                return listener.onItemLongClick(item);
            });

            /* The engine gives the whole address, e.g. tcp://1.2.3.4:5678 */
            int scheme = item.ip.indexOf("://");
            binding.address.setText(scheme < 0 ? item.ip : item.ip.substring(scheme + 3));
            binding.speeds.setText(context.getString(R.string.peer_speeds,
                    Formatter.formatShortFileSize(context, item.downSpeed),
                    Formatter.formatShortFileSize(context, item.upSpeed)));

            binding.security.setText(switch (item.security) {
                case PeerInfo.Security.ENCRYPTED -> R.string.peer_encrypted;
                case PeerInfo.Security.NOT_ENCRYPTED -> R.string.peer_not_encrypted;
                default -> R.string.peer_connecting;
            });
            if (item.security == PeerInfo.Security.NOT_ENCRYPTED) {
                binding.security.setTextColor(context.getColor(R.color.peer_not_encrypted));
            } else {
                binding.security.setTextColor(securityColor);
            }

            String connection = switch (item.connectionType) {
                case PeerInfo.ConnectionType.WEB -> context.getString(R.string.peer_connection_type_web);
                case PeerInfo.ConnectionType.UTP -> context.getString(R.string.peer_connection_type_utp);
                default -> context.getString(R.string.peer_connection_type_bittorrent);
            };
            binding.info.setText(context.getString(R.string.peer_info,
                    item.progress,
                    TextUtils.isEmpty(item.client) ? connection : connection + ", " + item.client,
                    Formatter.formatShortFileSize(context, item.totalDownload),
                    Formatter.formatShortFileSize(context, item.totalUpload)));
        }
    }
}
